package crosis47.minecraft.smartpack.storage;

import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

public final class PlayerExclusionStore {

    private static final String AUTO_PACK_PREFERENCES_TABLE = "player_auto_pack_preferences";

    private final JavaPlugin plugin;
    private final File databaseFile;
    private final ScheduledExecutorService writeExecutor;
    private final Set<CompletableFuture<Void>> outstandingWrites = ConcurrentHashMap.newKeySet();
    // Owned by the writer. A newer submission replaces any failed snapshot for the same setting.
    private final Map<WriteKey, SqlWrite> failedWrites = new LinkedHashMap<>();

    public PlayerExclusionStore(
            final JavaPlugin plugin,
            final File databaseFile
    ) {
        this.plugin = plugin;
        this.databaseFile = databaseFile;
        this.writeExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, plugin.getName() + "-sqlite-writer");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void initialize() throws SQLException {
        ensureDataDirectoryExists();

        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException("SQLite JDBC driver is not available.", ex);
        }

        try (Connection connection = openConnection()) {
            createSchema(connection);
        }
        writeExecutor.scheduleWithFixedDelay(this::retryFailedWrites, 5, 5, TimeUnit.SECONDS);
    }

    public Map<UUID, Set<Material>> loadPersistentExclusions() throws SQLException {
        Map<UUID, Set<Material>> exclusionsByPlayer = new HashMap<>();

        try (
                Connection connection = openConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT player_uuid, material FROM player_excluded_inputs ORDER BY player_uuid, material"
                );
                ResultSet resultSet = statement.executeQuery()
        ) {
            while (resultSet.next()) {
                String rawPlayerId = resultSet.getString("player_uuid");
                String rawMaterial = resultSet.getString("material");

                UUID playerId;
                try {
                    playerId = UUID.fromString(rawPlayerId);
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("Skipping invalid player UUID in player-exclusions.db: " + rawPlayerId);
                    continue;
                }

                Material material = Material.matchMaterial(rawMaterial);
                if (material == null || !material.isItem()) {
                    plugin.getLogger().warning("Skipping invalid excluded pack material in player-exclusions.db: "
                            + rawMaterial);
                    continue;
                }

                exclusionsByPlayer.computeIfAbsent(playerId, ignored -> EnumSet.noneOf(Material.class))
                        .add(material);
            }
        }

        return exclusionsByPlayer;
    }

    public Map<UUID, Boolean> loadAutoPackPreferences() throws SQLException {
        Map<UUID, Boolean> preferencesByPlayer = new HashMap<>();

        try (
                Connection connection = openConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT player_uuid, enabled FROM " + AUTO_PACK_PREFERENCES_TABLE + " ORDER BY player_uuid"
                );
                ResultSet resultSet = statement.executeQuery()
        ) {
            while (resultSet.next()) {
                String rawPlayerId = resultSet.getString("player_uuid");

                UUID playerId;
                try {
                    playerId = UUID.fromString(rawPlayerId);
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("Skipping invalid player UUID in auto-pack preferences: "
                            + rawPlayerId);
                    continue;
                }

                preferencesByPlayer.put(playerId, resultSet.getInt("enabled") != 0);
            }
        }

        return preferencesByPlayer;
    }

    private void replacePersistentExclusions(
            final UUID playerId,
            final Set<Material> materials
    ) throws SQLException {
        writeTransaction(connection -> {
            try (PreparedStatement deleteStatement = connection.prepareStatement(
                    "DELETE FROM player_excluded_inputs WHERE player_uuid = ?")) {
                deleteStatement.setString(1, playerId.toString());
                deleteStatement.executeUpdate();
            }

            for (Material material : materials) {
                insertPersistentExclusion(connection, playerId, material);
            }
        });
    }

    public CompletableFuture<Void> replacePersistentExclusionsAsync(
            final UUID playerId,
            final Set<Material> materials
    ) {
        Set<Material> snapshot = materials == null || materials.isEmpty()
                ? EnumSet.noneOf(Material.class)
                : EnumSet.copyOf(materials);

        return submitWrite(new WriteKey(playerId, "persistent exclusions"),
                () -> replacePersistentExclusions(playerId, snapshot));
    }

    private void setAutoPackEnabled(
            final UUID playerId,
            final boolean enabled
    ) throws SQLException {
        writeTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT OR REPLACE INTO " + AUTO_PACK_PREFERENCES_TABLE + " (player_uuid, enabled) VALUES (?, ?)")) {
                statement.setString(1, playerId.toString());
                statement.setInt(2, enabled ? 1 : 0);
                statement.executeUpdate();
            }
        });
    }

    public CompletableFuture<Void> setAutoPackEnabledAsync(
            final UUID playerId,
            final boolean enabled
    ) {
        return submitWrite(new WriteKey(playerId, "auto-pack preference"),
                () -> setAutoPackEnabled(playerId, enabled));
    }

    // The future reports the first attempt. Failed values stay queued for retry while enabled.
    private synchronized CompletableFuture<Void> submitWrite(final WriteKey key, final SqlWrite write) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        outstandingWrites.add(result);
        try {
            writeExecutor.execute(() -> {
                try {
                    write.run();
                    if (failedWrites.remove(key) != null) {
                        logRecoveredWrite(key);
                    }
                    result.complete(null);
                } catch (SQLException | RuntimeException ex) {
                    failedWrites.put(key, write);
                    plugin.getLogger().log(Level.WARNING, "Could not save " + key.setting() + " for player "
                            + key.playerId() + ". The latest change remains active and will be retried.", ex);
                    result.completeExceptionally(ex);
                } finally {
                    outstandingWrites.remove(result);
                }
            });
        } catch (RejectedExecutionException ex) {
            outstandingWrites.remove(result);
            plugin.getLogger().log(Level.SEVERE, "SQLite writer is closed. Could not queue " + key.setting()
                    + " for player " + key.playerId() + ".", ex);
            result.completeExceptionally(ex);
        }
        return result;
    }

    private void retryFailedWrites() {
        var entries = failedWrites.entrySet().iterator();
        while (!Thread.currentThread().isInterrupted() && entries.hasNext()) {
            var entry = entries.next();
            try {
                entry.getValue().run();
                entries.remove();
                logRecoveredWrite(entry.getKey());
            } catch (SQLException | RuntimeException ex) {
                // The write already logged a failure. Keep it pending until storage recovers.
            }
        }
    }

    private void logRecoveredWrite(final WriteKey key) {
        plugin.getLogger().info("Saved pending " + key.setting() + " for player " + key.playerId() + ".");
    }

    public void shutdown() {
        Future<Integer> finalRetry = beginShutdown();
        if (finalRetry == null) {
            return;
        }
        try {
            int unsaved = finalRetry.get(10, TimeUnit.SECONDS);
            if (unsaved != 0) {
                plugin.getLogger().severe("SQLite storage is still unavailable at shutdown. "
                        + unsaved + " player setting change(s) were not saved.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            abortShutdown(finalRetry, ex);
        } catch (ExecutionException | TimeoutException ex) {
            abortShutdown(finalRetry, ex);
        }
    }

    private synchronized Future<Integer> beginShutdown() {
        if (writeExecutor.isShutdown()) {
            return null;
        }
        Future<Integer> finalRetry = writeExecutor.submit(() -> {
            retryFailedWrites();
            return failedWrites.size();
        });
        writeExecutor.shutdown();
        return finalRetry;
    }

    private void abortShutdown(final Future<Integer> finalRetry, final Exception failure) {
        finalRetry.cancel(true);
        writeExecutor.shutdownNow();
        outstandingWrites.forEach(result -> result.completeExceptionally(failure));
        outstandingWrites.clear();
        plugin.getLogger().log(Level.SEVERE, "Could not finish saving player settings at shutdown.", failure);
    }

    private void writeTransaction(final SqlTransaction write) throws SQLException {
        try (Connection connection = openConnection()) {
            connection.setAutoCommit(false);
            try {
                write.run(connection);
                if (Thread.currentThread().isInterrupted()) {
                    throw new SQLException("SQLite write interrupted before commit.");
                }
                connection.commit();
            } catch (SQLException | RuntimeException ex) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    ex.addSuppressed(rollbackFailure);
                }
                throw ex;
            }
        }
    }

    private Connection openConnection() throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + databaseFile.getAbsolutePath());
        try {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA busy_timeout = 5000");
                statement.execute("PRAGMA foreign_keys = ON");
            }
            return connection;
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                ex.addSuppressed(closeFailure);
            }
            throw ex;
        }
    }

    private void ensureDataDirectoryExists() throws SQLException {
        File parent = databaseFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new SQLException("Could not create plugin data folder for SQLite exclusions.");
        }
    }

    private void createSchema(final Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS player_excluded_inputs (
                        player_uuid TEXT NOT NULL,
                        material TEXT NOT NULL,
                        PRIMARY KEY (player_uuid, material)
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS %s (
                        player_uuid TEXT NOT NULL PRIMARY KEY,
                        enabled INTEGER NOT NULL CHECK (enabled IN (0, 1))
                    )
                    """.formatted(AUTO_PACK_PREFERENCES_TABLE));
            statement.execute("""
                    CREATE INDEX IF NOT EXISTS idx_player_excluded_inputs_player_uuid
                    ON player_excluded_inputs (player_uuid)
                    """);
        }
    }

    private void insertPersistentExclusion(
            final Connection connection,
            final UUID playerId,
            final Material material
    ) throws SQLException {
        try (
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT OR IGNORE INTO player_excluded_inputs (player_uuid, material) VALUES (?, ?)"
                )
        ) {
            statement.setString(1, playerId.toString());
            statement.setString(2, material.name());
            statement.executeUpdate();
        }
    }

    private record WriteKey(UUID playerId, String setting) {}

    @FunctionalInterface
    private interface SqlWrite {
        void run() throws SQLException;
    }

    @FunctionalInterface
    private interface SqlTransaction {
        void run(Connection connection) throws SQLException;
    }
}

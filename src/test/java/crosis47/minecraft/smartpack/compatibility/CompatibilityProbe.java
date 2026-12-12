package crosis47.minecraft.smartpack.compatibility;

import crosis47.minecraft.smartpack.ActivationMode;
import crosis47.minecraft.smartpack.PackRule;
import crosis47.minecraft.smartpack.SmartPack;
import crosis47.minecraft.smartpack.commands.PackCommand;
import crosis47.minecraft.smartpack.storage.PlayerExclusionStore;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.command.CommandException;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.stream.Collectors;

/** Runs inside a disposable Paper server; never packaged in the production plugin. */
public final class CompatibilityProbe extends JavaPlugin {
    private static final UUID STORAGE_PLAYER = UUID.fromString("742139be-01a8-4c57-a745-52474c050009");

    @Override
    public void onEnable() {
        PackRecipeProbe recipes = new PackRecipeProbe(this);
        recipes.registerRecipes();
        Bukkit.getScheduler().runTask(this, () -> {
            try {
                SmartPack plugin = (SmartPack) Bukkit.getPluginManager().getPlugin("SmartPack");
                if (Boolean.getBoolean("smartpack.compatibility.invalidStartup")) {
                    require(plugin != null && !plugin.isEnabled(), "invalid startup config disables SmartPack");
                    require(Bukkit.getRecipe(new NamespacedKey(plugin, "smart_packer")) == null
                                    && Files.notExists(plugin.getDataFolder().toPath().resolve("player-exclusions.db")),
                            "invalid startup leaves the Smart Packer recipe and SQLite storage uninitialized");
                    finish(null);
                    return;
                }
                require(plugin != null && plugin.isEnabled(), "SmartPack enabled with SQLite storage");
                if (Boolean.getBoolean("smartpack.compatibility.restart")) {
                    checkRecoveredSettings(plugin);
                    getLogger().info("PASS: Restart loads recovered exclusions and preference from the existing database");
                    finish(null);
                    return;
                }
                checkFirstRunConfig(plugin);
                recipes.run(plugin);
                checkCompatibility(plugin);
                new SmartPackerProbe(this, plugin).run(this::finish);
            } catch (Throwable failure) {
                finish(failure);
            }
        });
    }

    private void finish(final Throwable failure) {
        if (failure == null) {
            getLogger().info("SMARTPACK_COMPATIBILITY_PASS " + Bukkit.getMinecraftVersion());
        } else {
            getLogger().severe("SMARTPACK_COMPATIBILITY_FAIL");
            failure.printStackTrace();
        }
        Bukkit.shutdown();
    }

    private void checkCompatibility(final SmartPack plugin) throws Exception {
        require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pack reload"), "reload command registered");
        require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "smartpack:pack reload"), "namespaced reload command registered");

        plugin.getConfig().set("activation.mode", "SMART_PACKER_ITEM");
        plugin.getConfig().set("activation.smart_packer_item.cooldown.enabled", true);
        plugin.saveConfig();
        plugin.reloadPluginConfig();
        require(plugin.getConfig().getBoolean("activation.smart_packer_item.cooldown.enabled"),
                "explicit getConfig edits persist through saveConfig and reload");
        ItemStack packer = plugin.createSmartPackerItem();
        require(plugin.isSmartPackerItem(packer), "Smart Packer persistent marker");
        require(plugin.updateSmartPackerItemLore(packer, 100), "cooldown tooltip update");
        require(plugin.isSmartPackerItem(packer), "marker survives tooltip update");
        NamespacedKey recipeKey = new NamespacedKey(plugin, "smart_packer");
        require(Bukkit.getRecipe(recipeKey) != null, "crafting recipe registered");
        checkBedrockForms();

        PackCommand handler = HandlerList.getRegisteredListeners(plugin).stream().map(listener -> listener.getListener())
                .filter(PackCommand.class::isInstance).map(PackCommand.class::cast).findFirst().orElseThrow();
        checkConfigReloads(plugin, handler, recipeKey);
        checkPackSubcommands(plugin, handler);
        new ExclusionMenuProbe(plugin, handler, getLogger()).run();
        // Exercise the actual inventory transaction without requiring a connected player.
        Method tryPack = PackCommand.class.getDeclaredMethod("tryPack", Inventory.class, PackRule.class);
        tryPack.setAccessible(true);
        Inventory chest = Bukkit.createInventory(null, 27);
        chest.addItem(new ItemStack(Material.IRON_NUGGET, 64), new ItemStack(Material.IRON_NUGGET, 35));
        tryPack.invoke(handler, chest, new PackRule(Material.IRON_NUGGET, Material.IRON_INGOT, 9, 1));
        tryPack.invoke(handler, chest, new PackRule(Material.IRON_INGOT, Material.IRON_BLOCK, 9, 1));
        require(count(chest, Material.IRON_BLOCK) == 1 && count(chest, Material.IRON_INGOT) == 2
                && count(chest, Material.IRON_NUGGET) == 0, "tiered chest packing preserves totals");

        ItemStack[] full = new ItemStack[27];
        Arrays.setAll(full, index -> new ItemStack(Material.STONE, 64));
        full[0] = new ItemStack(Material.IRON_INGOT, 10);
        chest.setContents(full);
        ItemStack[] before = Arrays.stream(chest.getContents()).map(ItemStack::clone).toArray(ItemStack[]::new);
        tryPack.invoke(handler, chest, new PackRule(Material.IRON_INGOT, Material.IRON_BLOCK, 9, 1));
        require(Arrays.equals(before, chest.getContents()), "full inventory remains unchanged");

        checkStackAwarePacking(plugin, handler, tryPack, chest);
        checkPlayerSettingsStorage(plugin);
        checkStorageShutdownFailure(plugin);

        plugin.getConfig().set("activation.mode", "COMMAND");
        plugin.saveConfig();
        plugin.reloadPluginConfig();
        require(Bukkit.getRecipe(recipeKey) == null, "item recipe removed in command mode");
        checkChestCommand(plugin);
        checkNearbyCraftingTables(plugin, handler);
    }

    private void checkNearbyCraftingTables(final SmartPack plugin, final PackCommand handler) throws Exception {
        var config = plugin.getConfig();
        String rangeKey = "requirements.crafting_table_range";
        Method range = accessibleMethod(PackCommand.class, "getCraftingTableRange");
        Method scan = accessibleMethod(PackCommand.class, "isNearCraftingTable", Location.class, int.class);
        Method requirement = accessibleMethod(PackCommand.class, "getCraftingRequirementState", Player.class);
        Method command = accessibleMethod(PackCommand.class, "executeCommand", CommandSender.class, String[].class);
        var queueField = PackCommand.class.getDeclaredField("pendingAutoPack");
        queueField.setAccessible(true);
        var queued = (Map<?, ?>) queueField.get(handler);
        World world = Bukkit.getWorlds().getFirst();
        world.getChunkAt(60, 60);
        boolean[] sounded = {false, false};
        AtomicInteger lookups = new AtomicInteger();
        World observed = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getBlockAt" -> {
                            int x = (int) args[0];
                            int y = (int) args[1];
                            int z = (int) args[2];
                            if (y < world.getMinHeight() || y >= world.getMaxHeight()
                                    || !world.isChunkLoaded(x >> 4, z >> 4)) {
                                throw new AssertionError("Search touched a block outside the loaded, valid area");
                            }
                            lookups.incrementAndGet();
                        }
                        case "playSound" -> {
                            sounded[0] = args[1] == Sound.BLOCK_SMITHING_TABLE_USE;
                            return null;
                        }
                        case "sendGameEvent" -> {
                            sounded[1] = args[1] == GameEvent.BLOCK_ACTIVATE;
                            return null;
                        }
                        case "equals" -> { return proxy == args[0]; }
                    }
                    return method.invoke(world, args);
                });
        Location center = new Location(observed, 968.9, 100.9, 968.9);
        config.set(rangeKey, null);
        require((int) range.invoke(handler) == 5, "nearby range defaults to 5");
        require(!(boolean) scan.invoke(handler, center, 5) && lookups.get() == 515,
                "radius five visits exactly 515 block positions with every position loaded");
        config.set(rangeKey, Integer.MAX_VALUE);
        world.getChunkAt(61, 60);
        world.getChunkAt(60, 61);
        lookups.set(0);
        require((int) range.invoke(handler) == 8 && !(boolean) scan.invoke(handler, center, range.invoke(handler))
                        && lookups.get() == 2109,
                "oversized range is clamped to the 2,109-position sphere");
        config.set(rangeKey, -1);
        Block origin = world.getBlockAt(968, 100, 968);
        origin.setType(Material.CRAFTING_TABLE);
        require((int) range.invoke(handler) == 0 && (boolean) scan.invoke(handler, center, range.invoke(handler)),
                "negative range clamps to zero and checks only the current block");
        origin.setType(Material.AIR);
        config.set(rangeKey, 5);

        Block outside = world.getBlockAt(971, 105, 968);
        Block boundary = world.getBlockAt(971, 104, 968);
        outside.setType(Material.CRAFTING_TABLE);
        require(!(boolean) scan.invoke(handler, center, 5), "a crafting table just outside the sphere does not count");
        boundary.setType(Material.CRAFTING_TABLE);
        require((boolean) scan.invoke(handler, center, 5), "the exact three-four-five sphere boundary counts");
        require(!(boolean) scan.invoke(handler, new Location(Bukkit.getWorlds().get(1), 968, 100, 968), 5),
                "a table in a different world does not count");
        outside.setType(Material.AIR);

        for (int height : new int[]{world.getMinHeight(), world.getMaxHeight() - 1}) {
            Block table = world.getBlockAt(969, height, 969);
            Material original = table.getType();
            table.setType(Material.CRAFTING_TABLE);
            require((boolean) scan.invoke(handler, new Location(observed, 968, height, 968), 5),
                    "height boundary " + height + " counts without out-of-height reads");
            table.setType(original);
        }
        world.getChunkAt(70, 70);
        Location edge = new Location(observed, 1135, 110, 1135);
        require(!world.isChunkLoaded(71, 70) && !(boolean) scan.invoke(handler, edge, 5)
                        && !world.isChunkLoaded(71, 70),
                "an unloaded neighbor at a chunk edge stays unloaded");
        Block acrossEdge = world.getBlockAt(1136, 110, 1135);
        acrossEdge.setType(Material.CRAFTING_TABLE);
        require((boolean) scan.invoke(handler, edge, 5), "a crafting table across a loaded chunk edge counts");
        acrossEdge.setType(Material.AIR);
        require(!(boolean) scan.invoke(handler, edge, 5), "removal is visible on the next lookup at the same position");
        acrossEdge.setType(Material.CRAFTING_TABLE);
        require(!world.isChunkLoaded(70, 71) && (boolean) scan.invoke(handler, edge, 5)
                        && !world.isChunkLoaded(70, 71),
                "replacement is visible at the same position without loading another neighbor");
        acrossEdge.setType(Material.AIR);

        UUID id = UUID.fromString("742139be-01a8-4c57-a745-52474c050013");
        Inventory storage = Bukkit.createInventory(null, 36);
        PlayerInventory inventory = (PlayerInventory) Proxy.newProxyInstance(PlayerInventory.class.getClassLoader(),
                new Class<?>[]{PlayerInventory.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getStorageContents" -> storage.getStorageContents();
                    case "setStorageContents" -> { storage.setStorageContents((ItemStack[]) args[0]); yield null; }
                    case "getMaxStackSize" -> storage.getMaxStackSize();
                    default -> throw new UnsupportedOperationException(method.toString());
                });
        Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getLocation" -> center;
                    case "getWorld" -> observed;
                    case "getInventory" -> inventory;
                    case "getNearbyEntities" -> List.of();
                    case "sendMessage" -> null;
                    case "isOnline", "isConnected", "hasPermission" -> true;
                    default -> throw new UnsupportedOperationException(method.toString());
                });
        config.set("requirements.crafting_table_mode", "NEARBY_ONLY");
        config.set("activation.noise_without_crafting_table", true);
        config.set("auto_pack.enabled", true);
        config.set("auto_pack.triggers.crafting_table_nearby", true);
        plugin.setAutoPackEnabledForPlayer(id, true);
        try {
            Object state = requirement.invoke(handler, player);
            Method hasNearby = accessibleMethod(state.getClass(), "hasNearbyTable");
            require((boolean) hasNearby.invoke(state), "crafting eligibility accepts the exact boundary");
            seed(storage, 19);
            command.invoke(handler, player, new String[0]);
            require(packed(storage, 2, 1) && !sounded[0] && !sounded[1],
                    "the command packs quietly at the exact eligibility boundary");

            Location inside = center.clone().add(1, 0, 0);
            Location justOutside = center.clone().subtract(1, 0, 0);
            handler.onPlayerMove(new PlayerMoveEvent(player, center, inside));
            require(!queued.containsKey(id), "moving within range does not queue another nearby auto-pack");
            handler.onPlayerMove(new PlayerMoveEvent(player, justOutside, center));
            Object entry = queued.get(id);
            handler.onPlayerMove(new PlayerMoveEvent(player, justOutside, center));
            require(entry != null && queued.get(id) == entry, "nearby entry at the boundary queues once and coalesces");
            handler.onPlayerQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));

            boundary.setType(Material.AIR);
            require(!(boolean) hasNearby.invoke(requirement.invoke(handler, player)),
                    "crafting eligibility sees table removal at the same position");
            handler.onPlayerMove(new PlayerMoveEvent(player, justOutside, center));
            require(!queued.containsKey(id), "the removed table cannot trigger a new nearby auto-pack");
            config.set("requirements.crafting_table_mode", "DISABLED");
            seed(storage, 19);
            command.invoke(handler, player, new String[0]);
            require(packed(storage, 2, 1) && sounded[0] && sounded[1],
                    "when packing is allowed away from tables the command emits both sound and vibration");
        } finally {
            handler.onPlayerQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
            boundary.setType(Material.AIR);
            config.set("activation.noise_without_crafting_table", false);
        }
    }

    private void checkPlayerSettingsStorage(final SmartPack plugin) throws Exception {
        var storeField = SmartPack.class.getDeclaredField("playerExclusionStore");
        storeField.setAccessible(true);
        var store = (PlayerExclusionStore) storeField.get(plugin);
        UUID player = STORAGE_PLAYER;
        plugin.replacePackInputExcludedPersistent(player, Set.of(Material.IRON_INGOT));
        plugin.savePackInputExcludedPersistentAsync(player);
        plugin.setAutoPackEnabledForPlayer(player, false);

        Path database = plugin.getDataFolder().toPath().resolve("player-exclusions.db");
        // The probe runs against a disposable database. Wait for real committed rows.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!Set.of(Material.IRON_INGOT).equals(store.loadPersistentExclusions().get(player))
                || !Boolean.FALSE.equals(store.loadAutoPackPreferences().get(player))) {
            requireBeforeDeadline(deadline, "Initial player settings did not reach SQLite");
            Thread.sleep(20);
        }
        require(plugin.tryReloadPluginConfig()
                        && plugin.isPackInputExcluded(player, Material.IRON_INGOT)
                        && !plugin.isAutoPackEnabledForPlayer(player),
                "normal config reload retains exclusions and auto-pack preferences");

        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
             var sql = connection.createStatement()) {
            sql.executeUpdate("ALTER TABLE player_excluded_inputs RENAME TO probe_saved_exclusions");
            try {
                try {
                    store.loadPersistentExclusions();
                    throw new AssertionError("The probe did not trigger a SQLite read failure");
                } catch (SQLException expected) {
                    require(plugin.tryReloadPluginConfig() && plugin.isPackInputExcluded(player, Material.IRON_INGOT)
                                    && !plugin.isAutoPackEnabledForPlayer(player),
                            "config reload retains live player settings when SQLite reads would fail");
                }
            } finally {
                sql.executeUpdate("ALTER TABLE probe_saved_exclusions RENAME TO player_excluded_inputs");
            }

            var failures = new CountDownLatch(4);
            var recovered = new CountDownLatch(2);
            Handler capture = new Handler() {
                @Override public void publish(final LogRecord record) {
                    String message = record.getMessage();
                    if (message.contains(player.toString()) && message.startsWith("Could not save ")
                            && record.getThrown() instanceof SQLException) {
                        failures.countDown();
                    } else if (message.contains(player.toString()) && message.startsWith("Saved pending ")) {
                        recovered.countDown();
                    }
                }
                @Override public void flush() {}
                @Override public void close() {}
            };
            plugin.getLogger().addHandler(capture);
            try {
                sql.executeUpdate("""
                        CREATE TRIGGER probe_fail_exclusion BEFORE INSERT ON player_excluded_inputs
                        WHEN NEW.player_uuid = '%s' BEGIN SELECT RAISE(ABORT, 'probe exclusion write'); END
                        """.formatted(player));
                sql.executeUpdate("""
                        CREATE TRIGGER probe_fail_preference BEFORE INSERT ON player_auto_pack_preferences
                        WHEN NEW.player_uuid = '%s' BEGIN SELECT RAISE(ABORT, 'probe preference write'); END
                        """.formatted(player));
                try {
                    plugin.replacePackInputExcludedPersistent(player, Set.of(Material.GOLD_INGOT));
                    plugin.savePackInputExcludedPersistentAsync(player);
                    plugin.setAutoPackEnabledForPlayer(player, false);
                    plugin.replacePackInputExcludedPersistent(player, Set.of(Material.COPPER_INGOT, Material.REDSTONE));
                    plugin.savePackInputExcludedPersistentAsync(player);
                    plugin.setAutoPackEnabledForPlayer(player, true);

                    require(failures.await(4, TimeUnit.SECONDS), "failed writes report SQLite errors for both settings");
                    require(Set.of(Material.IRON_INGOT).equals(store.loadPersistentExclusions().get(player))
                                    && Boolean.FALSE.equals(store.loadAutoPackPreferences().get(player)),
                            "failed replacement rolls back and preserves the last saved player settings");
                    require(plugin.tryReloadPluginConfig(), "config reload succeeds while player writes are failing");
                    checkRecoveredSettings(plugin);
                } finally {
                    sql.executeUpdate("DROP TRIGGER probe_fail_exclusion");
                    sql.executeUpdate("DROP TRIGGER probe_fail_preference");
                }
                require(recovered.await(8, TimeUnit.SECONDS), "retry reports that both pending settings were saved");
                require(Set.of(Material.COPPER_INGOT, Material.REDSTONE).equals(store.loadPersistentExclusions().get(player))
                                && Boolean.TRUE.equals(store.loadAutoPackPreferences().get(player)),
                        "recovery saves only the latest desired exclusions and preference");
            } finally {
                plugin.getLogger().removeHandler(capture);
            }
        }
    }

    private static void requireBeforeDeadline(final long deadline, final String message) {
        if (System.nanoTime() >= deadline) {
            throw new AssertionError(message);
        }
    }

    private void checkRecoveredSettings(final SmartPack plugin) {
        require(Set.of(Material.COPPER_INGOT, Material.REDSTONE)
                        .equals(plugin.getPackInputExcludedPersistentSnapshot(STORAGE_PLAYER))
                        && plugin.isAutoPackEnabledForPlayer(STORAGE_PLAYER),
                "the latest intended exclusions and preference are active");
    }

    private void checkStorageShutdownFailure(final SmartPack plugin) throws Exception {
        Path database = Files.createTempFile(plugin.getDataFolder().toPath(), "probe-shutdown-", ".db");
        PlayerExclusionStore store = new PlayerExclusionStore(plugin, database.toFile());
        var reportedUnsaved = new AtomicInteger();
        Handler capture = new Handler() {
            @Override public void publish(final LogRecord record) {
                if (record.getMessage().contains("player setting change(s) were not saved.")) {
                    reportedUnsaved.incrementAndGet();
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        plugin.getLogger().addHandler(capture);
        try {
            store.initialize();
            store.replacePersistentExclusionsAsync(STORAGE_PLAYER, Set.of(Material.IRON_INGOT)).get(3, TimeUnit.SECONDS);
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
                 var sql = connection.createStatement()) {
                sql.executeUpdate("CREATE TABLE probe_parent (id INTEGER PRIMARY KEY)");
                sql.executeUpdate("""
                        CREATE TABLE probe_child (
                            parent INTEGER REFERENCES probe_parent(id) DEFERRABLE INITIALLY DEFERRED
                        )
                        """);
                sql.executeUpdate("""
                        CREATE TRIGGER probe_fail_commit AFTER INSERT ON player_excluded_inputs
                        BEGIN INSERT INTO probe_child VALUES (1); END
                        """);
            }
            try {
                store.replacePersistentExclusionsAsync(STORAGE_PLAYER, Set.of(Material.GOLD_INGOT))
                        .get(3, TimeUnit.SECONDS);
                throw new AssertionError("The probe did not trigger a deferred SQLite commit failure");
            } catch (ExecutionException expected) {
                require(expected.getCause() instanceof SQLException
                                && expected.getCause().getMessage().contains("FOREIGN KEY"),
                        "the write result reports a deferred SQLite commit failure");
            }
            store.shutdown();
            require(reportedUnsaved.get() == 1
                            && Set.of(Material.IRON_INGOT).equals(store.loadPersistentExclusions().get(STORAGE_PLAYER)),
                    "shutdown reports the failed final retry and the last committed exclusions remain readable");
        } finally {
            store.shutdown();
            plugin.getLogger().removeHandler(capture);
            Files.deleteIfExists(database);
        }
    }

    private void checkStackAwarePacking(
            final SmartPack plugin, final PackCommand handler, final Method tryPack, final Inventory chest
    ) throws Exception {
        PackRule ironRule = new PackRule(Material.IRON_INGOT, Material.IRON_BLOCK, 9, 1);
        ItemStack namedInput = namedStack(Material.IRON_INGOT, 9);
        ItemStack markedInput = ItemStack.of(Material.IRON_INGOT, 11);
        markedInput.editMeta(meta -> meta.getPersistentDataContainer().set(
                new NamespacedKey(this, "keep"), PersistentDataType.INTEGER, 1));
        ItemStack customLimitInput = ItemStack.of(Material.IRON_INGOT, 7);
        customLimitInput.editMeta(meta -> meta.setMaxStackSize(8));
        ItemStack namedOutput = namedStack(Material.IRON_BLOCK, 63);
        ItemStack customLimitOutput = ItemStack.of(Material.IRON_BLOCK, 7);
        customLimitOutput.editMeta(meta -> meta.setMaxStackSize(8));

        chest.clear();
        chest.setMaxStackSize(16);
        chest.setItem(0, namedInput);
        chest.setItem(1, markedInput);
        chest.setItem(2, customLimitInput);
        chest.setItem(3, ItemStack.of(Material.IRON_INGOT, 10));
        chest.setItem(4, ItemStack.of(Material.IRON_BLOCK, 15));
        chest.setItem(5, customLimitOutput);
        ItemStack[] before = snapshot(chest);
        tryPack.invoke(handler, chest, ironRule);
        require(before[0].equals(chest.getItem(0)) && before[1].equals(chest.getItem(1))
                        && before[2].equals(chest.getItem(2)) && before[5].equals(chest.getItem(5)),
                "named, plugin-marked and component-bearing stacks retain data and amounts");
        require(ItemStack.of(Material.IRON_INGOT).equals(chest.getItem(3))
                        && ItemStack.of(Material.IRON_BLOCK, 16).equals(chest.getItem(4)),
                "only plain input counts, and plain output fills a compatible stack to the inventory limit");

        chest.setMaxStackSize(64);
        ItemStack[] full = new ItemStack[chest.getSize()];
        Arrays.setAll(full, ignored -> ItemStack.of(Material.STONE, 64));
        full[0] = ItemStack.of(Material.IRON_INGOT, 10);
        full[1] = namedInput;
        full[2] = namedOutput;
        full[3] = customLimitOutput;
        chest.setContents(full);
        before = snapshot(chest);
        tryPack.invoke(handler, chest, ironRule);
        require(Arrays.equals(before, chest.getContents()), "incompatible output room cannot permit a partial write");

        chest.setItem(0, ItemStack.of(Material.IRON_INGOT, 19));
        chest.setItem(2, ItemStack.of(Material.IRON_BLOCK, 63));
        ItemStack[] oneBatchFits = snapshot(chest);
        tryPack.invoke(handler, chest, ironRule);
        require(Arrays.equals(oneBatchFits, chest.getContents()), "all batches stay untouched when only one would fit");
        chest.setContents(before);

        var config = plugin.getConfig();
        boolean originalList = config.getBoolean("display.list");
        boolean originalNearby = config.getBoolean("inventory_full.include_nearby_pickups");
        double originalRadius = config.getDouble("inventory_full.pickup_radius");
        try {
            var messages = new ArrayList<String>();
            var location = new Location(Bukkit.getWorlds().getFirst(), 0, 70, 0);
            Item pickup = (Item) Proxy.newProxyInstance(Item.class.getClassLoader(), new Class<?>[]{Item.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "isValid" -> true;
                        case "isDead" -> false;
                        case "getPickupDelay" -> 0;
                        case "getLocation" -> location;
                        case "getItemStack" -> ItemStack.of(Material.DIAMOND_SWORD);
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            UUID id = UUID.fromString("742139be-01a8-4c57-a745-52474c050015");
            AtomicInteger scans = new AtomicInteger();
            Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "sendMessage" -> { messages.add((String) args[0]); yield null; }
                        case "getLocation" -> location;
                        case "getNearbyEntities" -> {
                            scans.incrementAndGet();
                            require(Arrays.equals(args, new Object[]{16.0D, 16.0D, 16.0D}), "nearby scan radius is capped");
                            yield List.of(pickup);
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });

            config.set("inventory_full.include_nearby_pickups", false);
            Method itemName = accessibleMethod(PackCommand.class, "getItemName", Material.class);
            String ingotName = (String) itemName.invoke(handler, Material.IRON_INGOT);
            String blockName = (String) itemName.invoke(handler, Material.IRON_BLOCK);
            for (boolean showList : List.of(true, false)) {
                config.set("display.list", showList);
                messages.clear();
                runPackFeedback(handler, player, chest);
                require(messages.size() == (showList ? 2 : 1)
                                && messages.getLast().contains("1 additional slot(s) needed")
                                && (!showList || messages.getFirst().contains("10 " + ingotName)
                                        && messages.getFirst().contains("1 " + blockName + " + 1 " + ingotName)),
                        "blocked feedback counts only plain items and reports the actual shortfall with display.list="
                                + showList + " (received " + messages + ")");
                require(Arrays.equals(before, chest.getContents()), "blocked feedback leaves all slots unchanged");
            }

            config.set("inventory_full.include_nearby_pickups", true);
            config.set("inventory_full.pickup_radius", 500.0D);
            messages.clear();
            runPackFeedback(handler, player, chest);
            require(scans.get() == 1 && messages.size() == 2
                            && messages.getFirst().contains("1 additional slot(s) needed")
                            && messages.getLast().contains("Nearby drops may take about 1 extra slot(s)"),
                    "nearby-drop estimate is separate from the actual capacity result");

            config.set("inventory_full.include_nearby_pickups", false);
            chest.setItem(4, ItemStack.of(Material.GOLD_INGOT, 10));
            messages.clear();
            runPackFeedback(handler, player, chest);
            require(messages.size() == 1 && messages.getFirst().contains("Free 1 slot(s) to pack at least one"),
                    "multiple blocked conversions report enough slots to unblock one");

            chest.setItem(0, ItemStack.of(Material.IRON_INGOT, 8));
            chest.setItem(4, ItemStack.of(Material.STONE, 64));
            messages.clear();
            runPackFeedback(handler, player, chest);
            require(messages.size() == 1 && messages.getFirst().contains("do not have any valid"),
                    "custom items do not count toward an eligible batch or a blocked recipe");

            chest.clear();
            chest.setItem(0, ItemStack.of(Material.IRON_INGOT, 10));
            chest.setItem(1, namedInput);
            plugin.setPackInputExcludedNextRun(id, Material.IRON_INGOT, true);
            messages.clear();
            runPackFeedback(handler, player, chest);
            require(messages.getLast().contains("Skipped excluded materials: 10 " + ingotName),
                    "excluded materials feedback counts only plain stacks");

            messages.clear();
            runPackFeedback(handler, player, chest);
            require(messages.equals(List.of("Packed 10 items down to 2."))
                            && ItemStack.of(Material.IRON_INGOT).equals(chest.getItem(0))
                            && namedInput.equals(chest.getItem(1))
                            && ItemStack.of(Material.IRON_BLOCK).equals(chest.getItem(2)),
                    "packing summary includes the plain remainder and preserves the named input");

            // Pass a fitting inventory straight to the feedback check, bypassing the normal commit.
            chest.clear();
            chest.setItem(0, ItemStack.of(Material.IRON_INGOT, 10));
            before = snapshot(chest);
            Object state = accessibleMethod(PackCommand.class, "getCraftingRequirementState", Player.class)
                    .invoke(handler, player);
            accessibleMethod(PackCommand.class, "evaluateRemainingInventoryFailures", Player.class,
                    Inventory.class, List.class, state.getClass(), boolean.class, Predicate.class)
                    .invoke(handler, player, chest, List.of(ironRule), state, false, (Predicate<Material>) ignored -> false);
            require(Arrays.equals(before, chest.getContents()), "a fitting read-only simulation never writes to storage");

            ItemStack[] changed = snapshot(chest);
            changed[0].setAmount(11);
            AtomicInteger reads = new AtomicInteger();
            AtomicInteger writes = new AtomicInteger();
            Inventory changing = (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(),
                    new Class<?>[]{Inventory.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getStorageContents" -> reads.getAndIncrement() == 0 ? chest.getStorageContents() : changed;
                        case "setStorageContents" -> { writes.incrementAndGet(); yield null; }
                        default -> method.invoke(chest, args);
                    });
            Object attempt = tryPack.invoke(handler, changing, ironRule);
            require((boolean) accessibleMethod(attempt.getClass(), "inventoryChanged").invoke(attempt)
                            && writes.get() == 0,
                    "a changed inventory snapshot cannot be overwritten by the commit");
        } finally {
            config.set("display.list", originalList);
            config.set("inventory_full.include_nearby_pickups", originalNearby);
            config.set("inventory_full.pickup_radius", originalRadius);
        }
    }

    private static ItemStack namedStack(final Material material, final int amount) {
        ItemStack stack = ItemStack.of(material, amount);
        stack.editMeta(meta -> meta.displayName(Component.text("Keep this stack")));
        return stack;
    }

    private static void runPackFeedback(final PackCommand handler, final Player player, final Inventory inventory)
            throws ReflectiveOperationException {
        runPackFeedback(handler, player, inventory, null);
    }

    static void runPackFeedback(
            final PackCommand handler, final Player player, final Inventory inventory, final Runnable betweenPasses
    ) throws ReflectiveOperationException {
        Class<?> owner = PackCommand.class;
        Object state = accessibleMethod(owner, "getCraftingRequirementState", Player.class).invoke(handler, player);
        Class<?> executionType = Class.forName(owner.getName() + "$PackExecution");
        var constructor = executionType.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object execution = constructor.newInstance();
        Class<?> requestType = Class.forName(owner.getName() + "$PackRequest");
        Object request = accessibleMethod(requestType, "command").invoke(null);
        Method pass = accessibleMethod(owner, "pack", Player.class, Inventory.class, state.getClass(),
                executionType, requestType);
        Object result = pass.invoke(handler, player, inventory, state, execution, request);
        accessibleMethod(executionType, "merge", result.getClass()).invoke(execution, result);
        if (betweenPasses != null) {
            betweenPasses.run();
            result = pass.invoke(handler, player, inventory, state, execution, request);
            accessibleMethod(executionType, "merge", result.getClass()).invoke(execution, result);
        }
        accessibleMethod(owner, "finishPackExecution", Player.class, state.getClass(), executionType,
                result.getClass(), requestType).invoke(handler, player, state, execution, result, request);
    }

    private static Method accessibleMethod(final Class<?> type, final String name, final Class<?>... parameters)
            throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private void checkFirstRunConfig(final SmartPack plugin) throws Exception {
        Path path = plugin.getDataFolder().toPath().resolve("config.yml");
        String generated = Files.readString(path);
        var saved = new YamlConfiguration();
        saved.loadFromString(generated);
        require(saved.getInt("config-version") > 0 && saved.getInt("config-version") == plugin.getConfig().getInt("config-version")
                && "COMMAND".equals(saved.getString("activation.mode")) && saved.isConfigurationSection("pack")
                && generated.contains("Reversible compression recipes are discovered"), "first run creates readable defaults with comments");
    }

    private void checkConfigReloads(final SmartPack plugin, final PackCommand handler, final NamespacedKey recipeKey)
            throws Exception {
        Path path = plugin.getDataFolder().toPath().resolve("config.yml");
        String original = Files.readString(path);
        int currentVersion = plugin.getConfig().getInt("config-version");
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(handler.createCommand());
        plugin.setPackInputExcluded(STORAGE_PLAYER, Material.FLINT, true);
        plugin.setPackInputExcludedNextRun(STORAGE_PLAYER, Material.COPPER_INGOT, true);
        plugin.setAutoPackEnabledForPlayer(STORAGE_PLAYER, false);

        try {
            Files.setLastModifiedTime(path, FileTime.fromMillis(1_700_000_000_000L));
            FileTime lastModified = Files.getLastModifiedTime(path);
            var messages = new ArrayList<String>();
            require(runReload(dispatcher, messages) == 1 && messages.size() == 1 && messages.getFirst().contains("config reloaded"),
                    "no-op reload gives success feedback");
            require(original.equals(Files.readString(path)) && lastModified.equals(Files.getLastModifiedTime(path)),
                    "current config is not rewritten on a no-op reload");

            String malformed = "# preserve malformed config marker\nactivation: [incomplete\n";
            Files.writeString(path, malformed);
            assertReloadRejected(plugin, recipeKey, dispatcher, "while parsing");
            require(malformed.equals(Files.readString(path)), "malformed YAML remains intact");

            Files.delete(path);
            assertReloadRejected(plugin, recipeKey, dispatcher, "NoSuchFileException");
            require(Files.notExists(path), "reload does not generate defaults for a missing file");
            Files.createDirectory(path);
            try {
                assertReloadRejected(plugin, recipeKey, dispatcher, "Could not read config.yml");
                require(Files.isDirectory(path), "read failure does not replace the config path");
            } finally {
                Files.delete(path);
            }

            String newer = "# preserve newer config marker\nconfig-version: " + (currentVersion + 1) + "\n";
            Files.writeString(path, newer);
            assertReloadRejected(plugin, recipeKey, dispatcher, "newer than supported version " + currentVersion);
            require(newer.equals(Files.readString(path)), "newer version and file contents remain intact");

            checkRejectedModes(plugin, recipeKey, dispatcher, path, original);
            Files.writeString(path, original);
            checkLinkedConfig(plugin, recipeKey, dispatcher, path, false);
            checkLinkedConfig(plugin, recipeKey, dispatcher, path, true);

            var edited = new YamlConfiguration();
            edited.loadFromString(original);
            edited.set("config-version", currentVersion - 1);
            edited.set("activation.smart_packer_item.recipe.shape", List.of("?"));
            String invalidRecipe = edited.saveToString();
            Files.writeString(path, invalidRecipe);
            assertReloadRejected(plugin, recipeKey, dispatcher, "Fix activation.smart_packer_item.recipe");
            require(invalidRecipe.equals(Files.readString(path)), "recipe validation precedes migration writes");

            edited.set("activation.smart_packer_item.recipe.shape", List.of("C"));
            edited.set("activation.mode", "  smart_packer_item  ");
            edited.set("requirements.crafting_table_mode", "  inventory_or_nearby  ");
            edited.set("message.reload", "Probe reload applied.");
            edited.set("validation.warn_if_not_reversible", false);
            edited.createSection("pack.FLINT", Map.of("output", "COBBLESTONE", "ratio_in", 3, "ratio_out", 1));
            String validMigration = edited.saveToString();
            Files.writeString(path, validMigration);
            checkConfigWriteFailure(plugin, recipeKey, dispatcher, path, validMigration);
            checkConcurrentConfigEdit(plugin, recipeKey, dispatcher, path, validMigration);

            messages.clear();
            require(runReload(dispatcher, messages) == 1 && messages.equals(List.of("Probe reload applied.")),
                    "recovery reload gives success feedback from the new settings");
            var migrated = new YamlConfiguration();
            migrated.loadFromString(Files.readString(path));
            require(migrated.getInt("config-version") == currentVersion && plugin.getConfig().getInt("config-version") == currentVersion,
                    "recovery writes and applies the upgraded config version");
            require(plugin.getActivationMode() == ActivationMode.SMART_PACKER_ITEM
                            && "  inventory_or_nearby  ".equals(plugin.getConfig().getString("requirements.crafting_table_mode")),
                    "21-to-22 migration accepts mixed-case and padded mode values");
            require("COBBLESTONE".equals(plugin.getPackRecipes().getString("FLINT.output")), "recovery applies the new packing catalog");
            var recipe = (ShapedRecipe) Bukkit.getRecipe(recipeKey);
            require(recipe != null && recipe.getShape().length == 1 && recipe.getShape()[0].length() == 1
                            && List.copyOf(recipe.getIngredientMap().values()).equals(List.of(new ItemStack(Material.CRAFTING_TABLE))),
                    "recovery registers the new one-ingredient Smart Packer recipe");
        } finally {
            plugin.clearAllPackInputsExcludedNextRun(STORAGE_PLAYER);
            Files.writeString(path, original);
            plugin.reloadConfig();
            require(plugin.getConfig().getInt("config-version") == currentVersion
                    && !"Probe reload applied.".equals(plugin.getConfig().getString("message.reload")),
                    "Bukkit reloadConfig restores the original settings");
        }
        getLogger().info("PASS: first-run config creation, strict reload, and recovery");
    }

    private void checkRejectedModes(final SmartPack plugin, final NamespacedKey recipeKey,
                                    final CommandDispatcher<CommandSourceStack> dispatcher,
                                    final Path path, final String original) throws Exception {
        var probe = createProbePlayer(Bukkit.getWorlds().getFirst(), UUID.randomUUID(), "ConfigProbe");
        Player player = probe.player();
        ItemStack packer = plugin.createSmartPackerItem();
        player.getInventory().setItem(0, packer.clone());
        player.setItemOnCursor(packer.clone());
        ItemStack[] before = snapshot(player.getInventory());
        Object playerList = probe.playerList();
        var playersField = Class.forName("net.minecraft.server.players.PlayerList").getDeclaredField("players");
        playersField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var onlinePlayers = (List<Object>) playersField.get(playerList);
        onlinePlayers.add(probe.handle());
        try {
            require(Bukkit.getOnlinePlayers().contains(player), "mode rejection tests an online synthetic player");
            for (String field : List.of("activation.mode", "requirements.crafting_table_mode")) {
                for (Object badValue : List.of("unknown_mode", "  ", List.of("COMMAND"))) {
                    var edited = new YamlConfiguration();
                    edited.loadFromString(original);
                    edited.set("config-version", 21);
                    edited.set("activation.smart_packer_item.recipe.shape", List.of("C"));
                    edited.createSection("pack.FLINT", Map.of("output", "COBBLESTONE", "ratio_in", 3, "ratio_out", 1));
                    edited.set(field, badValue);
                    byte[] supplied = edited.saveToString().getBytes(StandardCharsets.UTF_8);
                    Files.write(path, supplied);
                    assertReloadRejected(plugin, recipeKey, dispatcher, "Invalid " + field + " value");
                    require(Arrays.equals(supplied, Files.readAllBytes(path)), "invalid " + field + " leaves file bytes intact");
                    require(Arrays.equals(before, player.getInventory().getContents()) && packer.equals(player.getItemOnCursor()),
                            "invalid " + field + " preserves the online player's Smart Packers in inventory and on cursor");
                }
            }
        } finally {
            onlinePlayers.remove(probe.handle());
        }
    }

    private void checkLinkedConfig(final SmartPack plugin, final NamespacedKey recipeKey,
                                   final CommandDispatcher<CommandSourceStack> dispatcher,
                                   final Path path, final boolean symbolic) throws Exception {
        byte[] current = Files.readAllBytes(path);
        Path managed = Files.createTempFile(path.getParent(), "managed-config-", ".yml");
        Files.write(managed, current);
        boolean canCountHardLinks = path.getFileSystem().supportedFileAttributeViews().contains("unix");
        String kind = symbolic ? "symbolic link" : "hard link";
        Files.delete(path);
        try {
            try {
                if (symbolic) {
                    Files.createSymbolicLink(path, managed.getFileName());
                } else {
                    Files.createLink(path, managed);
                }
            } catch (UnsupportedOperationException unsupported) {
                getLogger().info("SKIP: provider cannot create a config " + kind);
                return;
            } catch (IOException failure) {
                if (symbolic && System.getProperty("os.name").startsWith("Windows")) {
                    getLogger().info("SKIP: Windows could not create the config symbolic link (" + failure.getMessage() + ")");
                    return;
                }
                throw failure;
            }
            require(Files.isSameFile(path, managed) && Files.isSymbolicLink(path) == symbolic,
                    "fixture is a real " + kind);
            if (!symbolic && canCountHardLinks) {
                require((int) Files.getAttribute(path, "unix:nlink") == 2, "hard-link fixture has exactly two names");
            }
            FileTime modified = Files.getLastModifiedTime(managed);
            require(plugin.tryReloadPluginConfig() && Files.isSameFile(path, managed)
                            && Arrays.equals(current, Files.readAllBytes(path)) && Arrays.equals(current, Files.readAllBytes(managed))
                            && modified.equals(Files.getLastModifiedTime(managed)),
                    "current config loads through a " + kind + " without rewriting it");

            var oldConfig = new YamlConfiguration();
            oldConfig.loadFromString(Files.readString(managed));
            oldConfig.set("config-version", 21);
            Files.writeString(managed, oldConfig.saveToString());
            byte[] previous = Files.readAllBytes(managed);
            if (symbolic || canCountHardLinks) {
                assertReloadRejected(plugin, recipeKey, dispatcher,
                        symbolic ? "config.yml is a symbolic link" : "config.yml has multiple hard links");
                require(Files.isSameFile(path, managed) && Files.isSymbolicLink(path) == symbolic
                                && Arrays.equals(previous, Files.readAllBytes(path)) && Arrays.equals(previous, Files.readAllBytes(managed)),
                        "refusing migration preserves both names and the bytes of the " + kind);
            } else {
                getLogger().info("SKIP: provider has no unix:nlink attribute for hard-link migration refusal");
                Path backup = Files.createTempFile(path.getParent(), "config-backup-", ".yml");
                try {
                    Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
                    require(!Files.isSameFile(path, backup), "backup is an independent copy of the hard-linked config");
                    Files.delete(path);
                    Files.copy(backup, path);
                    require(!Files.isSameFile(path, managed) && Arrays.equals(previous, Files.readAllBytes(path)),
                            "restored standalone config starts with the same bytes and has independent identity");
                    require(plugin.tryReloadPluginConfig() && plugin.getConfig().getInt("config-version") == 22
                                    && YamlConfiguration.loadConfiguration(path.toFile()).getInt("config-version") == 22
                                    && !Files.isSameFile(path, managed) && Arrays.equals(previous, Files.readAllBytes(backup))
                                    && Arrays.equals(previous, Files.readAllBytes(managed)),
                            "standalone copy migrates from 21 to 22 while the backup and managed name keep their bytes");
                } finally {
                    Files.delete(backup);
                }
            }
        } finally {
            Files.deleteIfExists(path);
            Files.write(path, current);
            Files.delete(managed);
        }
    }

    private void checkConcurrentConfigEdit(final SmartPack plugin, final NamespacedKey recipeKey,
                                           final CommandDispatcher<CommandSourceStack> dispatcher,
                                           final Path path, final String original) throws Exception {
        var edited = new YamlConfiguration();
        edited.loadFromString(original);
        edited.createSection("pack.CONCURRENT_PROBE", Map.of("output", "STONE", "ratio_in", 2, "ratio_out", 1));
        Files.writeString(path, edited.saveToString());
        String concurrent = "# written while the candidate was being validated\n" + original;
        Handler editDuringLoad = new Handler() {
            @Override public void publish(final LogRecord record) {
                if (record.getMessage().contains("CONCURRENT_PROBE")) {
                    try {
                        Files.writeString(path, concurrent);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        plugin.getLogger().addHandler(editDuringLoad);
        try {
            assertReloadRejected(plugin, recipeKey, dispatcher, "config.yml changed while SmartPack was loading it");
            require(concurrent.equals(Files.readString(path)), "concurrent edit remains intact after migration refusal");
        } finally {
            plugin.getLogger().removeHandler(editDuringLoad);
            Files.writeString(path, original);
        }
    }

    private void checkConfigWriteFailure(final SmartPack plugin, final NamespacedKey recipeKey,
                                         final CommandDispatcher<CommandSourceStack> dispatcher,
                                         final Path path, final String original) throws Exception {
        if (System.getProperty("os.name").startsWith("Windows")) {
            var attributes = Files.getFileAttributeView(path, DosFileAttributeView.class);
            attributes.setReadOnly(true);
            try {
                assertReloadRejected(plugin, recipeKey, dispatcher, "Could not write config.yml safely");
            } finally {
                attributes.setReadOnly(false);
            }
        } else if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Path directory = path.getParent();
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory);
            try {
                Files.setPosixFilePermissions(directory, permissions.stream()
                        .filter(permission -> !permission.name().endsWith("_WRITE")).collect(Collectors.toSet()));
                if (Files.isWritable(directory)) {
                    getLogger().info("SKIP: the probe account can write to a read-only config directory");
                    return;
                }
                assertReloadRejected(plugin, recipeKey, dispatcher, "Could not write config.yml safely");
            } finally {
                Files.setPosixFilePermissions(directory, permissions);
            }
        } else {
            getLogger().info("SKIP: config write failure simulation is unavailable on this filesystem");
            return;
        }
        require(original.equals(Files.readString(path)), "migration write failure preserves the original bytes");
        try (var files = Files.list(path.getParent())) {
            require(files.noneMatch(file -> file.getFileName().toString().endsWith(".yml.tmp")),
                    "migration write failure removes the staged file");
        }
        getLogger().info("PASS: config migration write failure preservation");
    }

    private void assertReloadRejected(final SmartPack plugin, final NamespacedKey recipeKey,
                                      final CommandDispatcher<CommandSourceStack> dispatcher, final String cause) throws Exception {
        var previousConfig = plugin.getConfig();
        var previousCatalog = plugin.getPackRecipes();
        var previousRecipe = (ShapedRecipe) Bukkit.getRecipe(recipeKey);
        var messages = new ArrayList<String>();
        var logs = new ArrayList<LogRecord>();
        Handler capture = new Handler() {
            @Override public void publish(final LogRecord record) { logs.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        plugin.getLogger().addHandler(capture);
        try {
            require(runReload(dispatcher, messages) == 0 && messages.size() == 1
                            && messages.getFirst().contains("reload failed") && messages.getFirst().contains("config.yml"),
                    "reload command reports only failure and points the sender to the log");
        } finally {
            plugin.getLogger().removeHandler(capture);
        }
        require(logs.stream().anyMatch(record -> record.getMessage().contains("config.yml")
                        && record.getMessage().contains("run /pack reload") && record.getThrown() != null
                        && record.getThrown().toString().contains(cause)), "server log identifies config path and cause " + cause);
        var recipe = (ShapedRecipe) Bukkit.getRecipe(recipeKey);
        require(plugin.getConfig() == previousConfig && plugin.getPackRecipes() == previousCatalog
                        && recipe != null && Arrays.equals(recipe.getShape(), previousRecipe.getShape())
                        && recipe.getIngredientMap().equals(previousRecipe.getIngredientMap())
                        && recipe.getResult().equals(previousRecipe.getResult()),
                "failed reload leaves the runtime settings, catalog, and registered recipe active");
        require(plugin.isPackInputExcluded(STORAGE_PLAYER, Material.FLINT)
                        && plugin.isPackInputExcludedNextRun(STORAGE_PLAYER, Material.COPPER_INGOT)
                        && !plugin.isAutoPackEnabledForPlayer(STORAGE_PLAYER),
                "failed reload preserves permanent exclusions, next-run skips, and the auto-pack preference");
    }

    private static int runReload(final CommandDispatcher<CommandSourceStack> dispatcher, final List<String> messages)
            throws CommandSyntaxException {
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> true;
                    case "sendMessage" -> {
                        messages.add((String) args[0]);
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        CommandSourceStack source = (CommandSourceStack) Proxy.newProxyInstance(CommandSourceStack.class.getClassLoader(),
                new Class<?>[]{CommandSourceStack.class}, (proxy, method, args) -> sender);
        return dispatcher.execute("pack reload", source);
    }

    private record ProbePlayer(Player player, Object handle, Object playerList) {}

    private static ProbePlayer createProbePlayer(final World world, final UUID id, final String name)
            throws ReflectiveOperationException {
        // A real Paper player/menu with a server-side connection and no client or world registration.
        Class<?> serverType = Class.forName("net.minecraft.server.MinecraftServer");
        Object server = Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
        Object level = world.getClass().getMethod("getHandle").invoke(world);
        Class<?> playerType = Class.forName("net.minecraft.server.level.ServerPlayer");
        Class<?> clientInfoType = Class.forName("net.minecraft.server.level.ClientInformation");
        Class<?> profileType = Class.forName("com.mojang.authlib.GameProfile");
        Object profile = profileType.getConstructor(UUID.class, String.class).newInstance(id, name);
        Object handle = playerType.getConstructor(serverType, level.getClass(), profileType, clientInfoType)
                .newInstance(server, level, profile, clientInfoType.getMethod("createDefault").invoke(null));
        Class<?> connectionType = Class.forName("net.minecraft.network.Connection");
        Class<?> flowType = Class.forName("net.minecraft.network.protocol.PacketFlow");
        Object connection = connectionType.getConstructor(flowType).newInstance(flowType.getField("SERVERBOUND").get(null));
        Class<?> cookieType = Class.forName("net.minecraft.server.network.CommonListenerCookie");
        Object cookie = cookieType.getMethod("createInitial", profileType, boolean.class).invoke(null, profile, false);
        Class.forName("net.minecraft.server.network.ServerGamePacketListenerImpl")
                .getConstructor(serverType, connectionType, playerType, cookieType)
                .newInstance(server, connection, handle, cookie);
        Player player = (Player) playerType.getMethod("getBukkitEntity").invoke(handle);
        Object playerList = serverType.getMethod("getPlayerList").invoke(server);
        return new ProbePlayer(player, handle, playerList);
    }

    private void checkChestCommand(final SmartPack plugin) throws ReflectiveOperationException {
        var world = Bukkit.getWorlds().getFirst();
        Block target = world.getBlockAt(100, world.getMinHeight() + 6, 100);
        Block neighbor = target.getRelative(BlockFace.EAST);
        target.setType(Material.CHEST);
        var config = plugin.getConfig();
        config.set("requirements.crafting_table_mode", "DISABLED");
        config.set("activation.noise_without_crafting_table", false);
        config.set("chest_pack.enabled", true);
        config.set("chest_pack.command", true);

        UUID id = UUID.fromString("742139be-01a8-4c57-a745-52474c050012");
        var probe = createProbePlayer(world, id, "ChestProbe");
        Player player = probe.player();
        Object handle = probe.handle();
        Class<?> playerType = handle.getClass();
        playerType.getMethod("setPos", double.class, double.class, double.class)
                .invoke(handle, target.getX() + 0.5, target.getY() - 1.2, target.getZ() - 2.5);
        Method setHeadYaw = playerType.getMethod("setYHeadRot", float.class);
        setHeadYaw.invoke(handle, 0.0f);
        playerType.getMethod("setXRot", float.class).invoke(handle, 0.0f);
        var playersField = Class.forName("net.minecraft.server.players.PlayerList").getDeclaredField("playersByUUID");
        playersField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var players = (Map<UUID, Object>) playersField.get(probe.playerList());
        players.put(id, handle);
        var permission = player.addAttachment(this);
        ChestOpenVeto veto = new ChestOpenVeto(player, target);
        Bukkit.getPluginManager().registerEvents(veto, this);
        try {
            require(player.hasPermission("smartpack.use") && player.hasPermission("smartpack.chest"),
                    "ordinary players have both chest command permissions by default");
            Inventory single = ((Chest) target.getState()).getInventory();
            seed(single, 19);
            ItemStack[] playerBefore = snapshot(player.getInventory());
            Bukkit.dispatchCommand(player, "pack chest");
            require(player.getOpenInventory().getTopInventory().equals(single) && packed(single, 2, 1),
                    "command opens and packs an allowed single chest in the same tick");
            require(Arrays.equals(playerBefore, player.getInventory().getContents()), "chest command preserves player inventory");
            player.closeInventory();

            seed(single, 19);
            ItemStack[] before = snapshot(single);
            for (String node : List.of("smartpack.use", "smartpack.chest")) {
                int interactions = veto.interactions;
                permission.setPermission(node, false);
                try {
                    Bukkit.dispatchCommand(player, "pack chest");
                } catch (CommandException denied) {
                    if (!(denied.getCause() instanceof CommandSyntaxException)) {
                        throw denied;
                    }
                }
                require(veto.interactions == interactions && Arrays.equals(before, single.getContents()),
                        "command requires " + node + " before opening or packing");
                permission.unsetPermission(node);
            }

            veto.denyInteraction = true;
            Bukkit.dispatchCommand(player, "pack chest");
            require(Arrays.equals(before, single.getContents()), "block interaction veto preserves every chest stack");
            veto.denyInteraction = false;
            veto.denyOpen = true;
            Bukkit.dispatchCommand(player, "pack chest");
            require(Arrays.equals(before, single.getContents()), "inventory open veto preserves every chest stack");
            veto.denyOpen = false;

            setHeadYaw.invoke(handle, 180.0f);
            int interactions = veto.interactions;
            Bukkit.dispatchCommand(player, "pack chest");
            require(veto.interactions == interactions && Arrays.equals(before, single.getContents()),
                    "command preserves every chest stack when the player looks away");
            setHeadYaw.invoke(handle, 0.0f);

            veto.onOpen = () -> permission.setPermission("smartpack.chest", false);
            Bukkit.dispatchCommand(player, "pack chest");
            require(Arrays.equals(before, single.getContents()), "permission revoked during open preserves every chest stack");
            player.closeInventory();
            veto.onOpen = () -> {};
            permission.unsetPermission("smartpack.chest");

            Chest locked = (Chest) target.getState();
            locked.setLockItem(new ItemStack(Material.TRIPWIRE_HOOK));
            locked.update();
            int opens = veto.opens;
            Bukkit.dispatchCommand(player, "pack chest");
            require(veto.opens == opens && Arrays.equals(before, single.getContents()), "vanilla lock blocks packing without a key");
            player.getInventory().setItemInMainHand(new ItemStack(Material.TRIPWIRE_HOOK));
            Bukkit.dispatchCommand(player, "pack chest");
            require(packed(single, 2, 1), "vanilla key allows the locked chest to pack");
            player.closeInventory();
            locked = (Chest) target.getState();
            locked.setLock(null);
            locked.update();

            Inventory combined = makeDoubleChest(target, neighbor, Material.CHEST);
            seed(combined, 10);
            combined.setItem(27, new ItemStack(Material.COPPER_INGOT, 18));
            before = snapshot(combined);
            neighbor.getRelative(BlockFace.UP).setType(Material.STONE);
            Bukkit.dispatchCommand(player, "pack chest");
            require(Arrays.equals(before, combined.getContents()), "obstruction above the other half blocks the whole double chest");
            neighbor.getRelative(BlockFace.UP).setType(Material.AIR);
            Bukkit.dispatchCommand(player, "pack chest");
            require(player.getOpenInventory().getTopInventory().getSize() == 54 && packed(combined, 3, 1),
                    "command opens and packs both halves of an allowed double chest in the same tick");
        } finally {
            player.closeInventory();
            player.removeAttachment(permission);
            players.remove(id);
            HandlerList.unregisterAll(veto);
            target.setType(Material.AIR);
            neighbor.setType(Material.AIR);
            neighbor.getRelative(BlockFace.UP).setType(Material.AIR);
        }
    }

    static Inventory makeDoubleChest(final Block first, final Block east, final Material material) {
        first.setBlockData(Bukkit.createBlockData("minecraft:" + material.getKey().getKey() + "[facing=north,type=left]"), false);
        east.setBlockData(Bukkit.createBlockData("minecraft:" + material.getKey().getKey() + "[facing=north,type=right]"), false);
        return ((Chest) first.getState()).getInventory();
    }

    static void seed(final Inventory inventory, final int copper) {
        inventory.clear();
        inventory.setItem(0, new ItemStack(Material.COPPER_INGOT, copper));
        inventory.setItem(2, new ItemStack(Material.ENDER_PEARL, 3));
    }

    static ItemStack[] snapshot(final Inventory inventory) {
        return Arrays.stream(inventory.getContents()).map(item -> item == null ? null : item.clone()).toArray(ItemStack[]::new);
    }

    static boolean packed(final Inventory inventory, final int blocks, final int ingots) {
        return count(inventory, Material.COPPER_BLOCK) == blocks && count(inventory, Material.COPPER_INGOT) == ingots
                && count(inventory, Material.ENDER_PEARL) == 3
                && Arrays.stream(inventory.getContents()).filter(item -> item != null && !item.getType().isAir())
                .mapToInt(ItemStack::getAmount).sum() == blocks + ingots + 3;
    }

    private static final class ChestOpenVeto implements Listener {
        private final Player player;
        private final Block target;
        private boolean denyInteraction;
        private boolean denyOpen;
        private Runnable onOpen = () -> {};
        private int interactions;
        private int opens;

        private ChestOpenVeto(final Player player, final Block target) {
            this.player = player;
            this.target = target;
        }

        @EventHandler
        public void onInteract(final PlayerInteractEvent event) {
            if (event.getPlayer() == player && target.equals(event.getClickedBlock())) {
                interactions++;
                if (denyInteraction) {
                    event.setCancelled(true);
                }
            }
        }

        @EventHandler
        public void onInventoryOpen(final InventoryOpenEvent event) {
            if (event.getPlayer() == player) {
                opens++;
                if (denyOpen) {
                    event.setCancelled(true);
                }
                onOpen.run();
            }
        }
    }

    private void checkPackSubcommands(final SmartPack plugin, final PackCommand handler) {
        var config = plugin.getConfig();
        Object oldMode = config.get("activation.mode");
        Object oldAuto = config.get("auto_pack.enabled");
        Object oldChest = config.get("chest_pack.enabled");
        Object oldChestCommand = config.get("chest_pack.command");
        try {
            require(visibleSubcommands(handler, Set.of("smartpack.use", "smartpack.chest", "smartpack.auto"))
                    .equals(Set.of("exclude")), "item mode advertises exclude to regular players");
            config.set("activation.mode", "COMMAND");
            config.set("auto_pack.enabled", true);
            config.set("chest_pack.enabled", true);
            config.set("chest_pack.command", true);
            require(visibleSubcommands(handler, Set.of("smartpack.use", "smartpack.chest", "smartpack.auto", "smartpack.reload"))
                    .equals(Set.of("exclude", "chest", "auto", "reload")), "command mode advertises all permitted literal subcommands");
            require(visibleSubcommands(handler, Set.of("smartpack.use", "smartpack.chest"))
                    .equals(Set.of("exclude", "chest")), "subcommand suggestions respect permissions");
            config.set("auto_pack.enabled", false);
            config.set("chest_pack.command", false);
            require(visibleSubcommands(handler, Set.of("smartpack.use", "smartpack.chest", "smartpack.auto"))
                    .equals(Set.of("exclude")), "disabled features are omitted from command suggestions");
        } finally {
            config.set("activation.mode", oldMode);
            config.set("auto_pack.enabled", oldAuto);
            config.set("chest_pack.enabled", oldChest);
            config.set("chest_pack.command", oldChestCommand);
        }
    }

    private Set<String> visibleSubcommands(final PackCommand handler, final Set<String> permissions) {
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> permissions.contains(args[0]));
        CommandSourceStack source = (CommandSourceStack) Proxy.newProxyInstance(CommandSourceStack.class.getClassLoader(),
                new Class<?>[]{CommandSourceStack.class}, (proxy, method, args) -> sender);
        return handler.createCommand().getChildren().stream().filter(node -> node.canUse(source))
                .map(node -> node.getName()).collect(Collectors.toSet());
    }

    private void checkBedrockForms() throws ReflectiveOperationException {
        if (!Boolean.getBoolean("smartpack.compatibility.requireBedrockProviders")) {
            getLogger().info("SMARTPACK_BEDROCK_FORMS_SKIP (plain Paper run)");
            return;
        }
        Method build = BedrockForms.class.getDeclaredMethod("createSimpleForm", ClassLoader.class, String.class,
                String.class, List.class, IntConsumer.class, Runnable.class);
        build.setAccessible(true);
        for (String name : List.of("Geyser-Spigot", "floodgate")) {
            var provider = Bukkit.getPluginManager().getPlugin(name);
            require(provider != null && provider.isEnabled(), name + " is enabled for Bedrock form checks");
            ClassLoader loader = provider.getClass().getClassLoader();
            Class<?> definitionType = loader.loadClass("org.geysermc.cumulus.form.impl.FormDefinition");
            Class<?> formType = loader.loadClass("org.geysermc.cumulus.form.Form");
            Object definition = loader.loadClass("org.geysermc.cumulus.form.impl.simple.SimpleFormDefinition")
                    .getMethod("instance").invoke(null);
            Method respond = definitionType.getMethod("handleFormResponse", formType, String.class);
            List<String> responses = new ArrayList<>();
            IntConsumer select = button -> responses.add(Integer.toString(button));
            Runnable dismiss = () -> responses.add("dismissed");
            List<BedrockForms.Button> buttons = List.of(
                    new BedrockForms.Button("Pack Inventory", "textures/items/bundle"),
                    new BedrockForms.Button("Pack Chest", "textures/blocks/chest_front"),
                    new BedrockForms.Button("Disable Auto", "textures/items/dye_powder_red"),
                    new BedrockForms.Button("Close", "textures/ui/cancel"));
            Object form = build.invoke(null, loader, "SmartPacker", "Auto mode: Enabled", buttons, select, dismiss);
            Object codec = definitionType.getMethod("codec").invoke(definition);
            String json = (String) loader.loadClass("org.geysermc.cumulus.form.util.FormCodec")
                    .getMethod("jsonData", formType).invoke(codec, form);
            require(json.contains("Auto mode: Enabled") && json.contains("\"type\":\"path\"")
                            && buttons.stream().allMatch(button -> json.contains(button.label()) && json.contains(button.texturePath())),
                    name + " encodes the SmartPacker status and four buttons with built-in icons");
            respond.invoke(definition, form, "0");
            respond.invoke(definition, form, "1");
            respond.invoke(definition, form, "2");
            respond.invoke(definition, form, "3");
            respond.invoke(definition, form, (String) null);
            Object packingOnly = build.invoke(null, loader, "SmartPacker", "Choose what to pack.",
                    List.of(buttons.get(0), buttons.get(1), buttons.get(3)), select, dismiss);
            respond.invoke(definition, packingOnly, "2");
            require(responses.equals(List.of("0", "1", "2", "3", "dismissed", "2")),
                    name + " returns the selected button and handles dismissals");
        }
    }

    private static int count(final Inventory inventory, final Material material) {
        return Arrays.stream(inventory.getContents())
                .filter(item -> item != null && item.getType() == material)
                .mapToInt(ItemStack::getAmount).sum();
    }

    private void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        getLogger().info("PASS: " + message);
    }
}

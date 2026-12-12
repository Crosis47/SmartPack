package crosis47.minecraft.smartpack;

import crosis47.minecraft.smartpack.commands.PackCommand;
import crosis47.minecraft.smartpack.requirements.CraftingTableMode;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import crosis47.minecraft.smartpack.storage.PlayerExclusionStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.SimpleBarChart;
import org.bstats.charts.SimplePie;
import org.bstats.charts.SingleLineChart;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Map;
import java.util.logging.Level;

public final class SmartPack extends JavaPlugin implements Listener {

    private static final int CURRENT_CONFIG_VERSION = 22;
    private static final int BSTATS_PLUGIN_ID = 31132;
    private static final String DEFAULT_SMART_PACKER_NAME = "Smart Packer";

    private volatile FileConfiguration activeConfig;
    private volatile PackRecipeCatalog packRecipeCatalog = new PackRecipeCatalog(new MemoryConfiguration(), List.of(), Set.of());
    private final Map<UUID, Set<Material>> excludedPackInputsByPlayer = new HashMap<>();
    private final Map<UUID, Set<Material>> nextRunExcludedPackInputsByPlayer = new HashMap<>();
    private final Map<UUID, Boolean> autoPackEnabledByPlayer = new HashMap<>();

    private NamespacedKey smartPackerRecipeKey;
    private NamespacedKey smartPackerItemKey;
    private PlayerExclusionStore playerExclusionStore;

    @Override
    public void onEnable() {
        smartPackerRecipeKey = new NamespacedKey(this, "smart_packer");
        smartPackerItemKey = new NamespacedKey(this, "smart_packer_item");

        LoadedConfig loaded = loadPluginConfig(true);
        if (loaded == null) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        activeConfig = loaded.config();
        try {
            playerExclusionStore = new PlayerExclusionStore(
                    this,
                    new File(getDataFolder(), "player-exclusions.db")
            );
            playerExclusionStore.initialize();
            Map<UUID, Set<Material>> storedExclusions = playerExclusionStore.loadPersistentExclusions();
            Map<UUID, Boolean> storedPreferences = playerExclusionStore.loadAutoPackPreferences();
            excludedPackInputsByPlayer.clear();
            excludedPackInputsByPlayer.putAll(storedExclusions);
            autoPackEnabledByPlayer.clear();
            autoPackEnabledByPlayer.putAll(storedPreferences);
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Failed to load SQLite player settings at startup.", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        PackCommand commandHandler = new PackCommand(this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(commandHandler.createCommand(),
                        "Pack materials into compact storage forms"));
        getServer().getPluginManager().registerEvents(commandHandler, this);
        getServer().getPluginManager().registerEvents(this, this);

        refreshSmartPackerRecipe(loaded.smartPackerRecipe());
        cleanupSmartPackerItemsForOnlinePlayers();
        startMetrics();

        getLogger().info("SmartPack enabled.");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServerLoad(final ServerLoadEvent event) {
        reloadPackRecipes();
    }

    @Override
    public void onDisable() {
        try {
            unregisterSmartPackerRecipe();
        } finally {
            if (playerExclusionStore != null) {
                playerExclusionStore.shutdown();
            }
        }
        getLogger().info("SmartPack disabled.");
    }

    private void startMetrics() {
        Metrics metrics = new Metrics(this, BSTATS_PLUGIN_ID);
        addCustomMetricsCharts(metrics);
    }

    private void addCustomMetricsCharts(final Metrics metrics) {
        metrics.addCustomChart(new SimplePie("activation_mode", () -> getActivationMode().name()));
        metrics.addCustomChart(new SimplePie("crafting_table_requirement", this::getCraftingTableRequirementMetric));
        metrics.addCustomChart(new SimplePie("auto_pack_state", this::getAutoPackStateMetric));
        metrics.addCustomChart(new SimplePie("auto_pack_default_preference", () -> booleanMetric(
                getConfig().getBoolean("auto_pack.default_enabled", false)
        )));
        metrics.addCustomChart(new SimplePie("chest_pack_mode", this::getChestPackModeMetric));
        metrics.addCustomChart(new SimplePie("smart_packer_cooldown_mode", () -> booleanMetric(
                isSmartPackerCooldownModeEnabled()
        )));
        metrics.addCustomChart(new SingleLineChart("configured_pack_recipes", this::countConfiguredPackRecipes));
        metrics.addCustomChart(new SingleLineChart("disabled_pack_recipes", () -> getDisabledPackInputs().size()));
        metrics.addCustomChart(new SimpleBarChart("auto_pack_triggers", this::getAutoPackTriggerMetric));
    }

    private String getCraftingTableRequirementMetric() {
        String mode = getConfig().getString("requirements.crafting_table_mode", "DISABLED");
        if (mode == null || mode.isBlank()) {
            return "DISABLED";
        }

        return switch (mode.trim().toUpperCase(Locale.ROOT)) {
            case "DISABLED", "INVENTORY_ONLY", "NEARBY_ONLY", "INVENTORY_OR_NEARBY" -> mode.trim().toUpperCase(Locale.ROOT);
            default -> "INVALID";
        };
    }

    private String getAutoPackStateMetric() {
        if (!getConfig().getBoolean("auto_pack.enabled", false)) {
            return "DISABLED";
        }

        if (isSmartPackerCooldownModeEnabled()) {
            return "DISABLED_BY_SMART_PACKER_COOLDOWN";
        }

        return isSmartPackerItemModeEnabled() ? "ENABLED_SMART_PACKER_ITEM" : "ENABLED_COMMAND";
    }

    private String getChestPackModeMetric() {
        if (!getConfig().getBoolean("chest_pack.enabled", true)) {
            return "DISABLED";
        }

        boolean commandEnabled = getConfig().getBoolean("chest_pack.command", true);
        boolean itemEnabled = getConfig().getBoolean("chest_pack.smart_packer_item", true);

        if (commandEnabled && itemEnabled) {
            return "COMMAND_AND_SMART_PACKER_ITEM";
        }
        if (commandEnabled) {
            return "COMMAND_ONLY";
        }
        if (itemEnabled) {
            return "SMART_PACKER_ITEM_ONLY";
        }

        return "NO_TRIGGERS_ENABLED";
    }

    private int countConfiguredPackRecipes() {
        ConfigurationSection packSection = getConfig().getConfigurationSection("pack");
        return packSection == null ? 0 : packSection.getKeys(false).size();
    }

    private Map<String, Integer> getAutoPackTriggerMetric() {
        Map<String, Integer> triggers = new LinkedHashMap<>();

        if (!getConfig().getBoolean("auto_pack.enabled", false)) {
            triggers.put("auto_pack_disabled", 1);
            return triggers;
        }

        putEnabledTrigger(triggers, "pickup", getConfig().getBoolean("auto_pack.triggers.pickup", true));
        putEnabledTrigger(triggers, "join", getConfig().getBoolean("auto_pack.triggers.join", false));
        putEnabledTrigger(triggers, "crafting_table_place", getConfig().getBoolean("auto_pack.triggers.crafting_table_place", true));
        putEnabledTrigger(triggers, "crafting_table_nearby", getConfig().getBoolean("auto_pack.triggers.crafting_table_nearby", true));

        if (triggers.isEmpty()) {
            triggers.put("no_triggers_enabled", 1);
        }

        return triggers;
    }

    private void putEnabledTrigger(final Map<String, Integer> triggers, final String trigger, final boolean enabled) {
        if (enabled) {
            triggers.put(trigger, 1);
        }
    }

    private String booleanMetric(final boolean value) {
        return value ? "ENABLED" : "DISABLED";
    }

    @Override
    public FileConfiguration getConfig() {
        FileConfiguration config = activeConfig;
        if (config == null) {
            throw new IllegalStateException("SmartPack has no valid configuration loaded.");
        }
        return config;
    }

    @Override
    public void reloadConfig() {
        reloadPluginConfig();
    }

    public void reloadPluginConfig() {
        tryReloadPluginConfig();
    }

    public boolean tryReloadPluginConfig() {
        LoadedConfig loaded = loadPluginConfig(false);
        if (loaded == null) {
            return false;
        }
        activeConfig = loaded.config();
        // Player settings stay authoritative in memory, including writes still waiting for SQLite.
        refreshSmartPackerRecipe(loaded.smartPackerRecipe());
        packRecipeCatalog = loaded.catalog();
        cleanupSmartPackerItemsForOnlinePlayers();
        Bukkit.getOnlinePlayers().forEach(Player::updateCommands);
        return true;
    }

    public boolean isPackInputDisabled(final Material material) {
        return material != null && getDisabledPackInputs().contains(material);
    }

    public Set<Material> getDisabledPackInputs() {
        return packRecipeCatalog.disabledInputs();
    }

    /** Returns the effective recipes in configuration form. Edit the pack section of getConfig() to change rules. */
    public ConfigurationSection getPackRecipes() {
        return packRecipeCatalog.rules();
    }

    public List<PackRule> getEffectivePackRules() {
        return packRecipeCatalog.effectiveRules();
    }

    public boolean isPackInputExcluded(final UUID playerId, final Material material) {
        if (playerId == null || material == null) {
            return false;
        }

        Set<Material> excludedInputs = excludedPackInputsByPlayer.get(playerId);
        return excludedInputs != null && excludedInputs.contains(material);
    }

    public boolean isPackInputExcludedNextRun(final UUID playerId, final Material material) {
        if (playerId == null || material == null) {
            return false;
        }

        Set<Material> excludedInputs = nextRunExcludedPackInputsByPlayer.get(playerId);
        return excludedInputs != null && excludedInputs.contains(material);
    }

    public boolean isPackInputExcludedForRun(final UUID playerId, final Material material) {
        return isPackInputExcluded(playerId, material)
                || isPackInputExcludedNextRun(playerId, material);
    }

    public Set<Material> getPackInputExcludedPersistentSnapshot(final UUID playerId) {
        return copyMaterialSet(excludedPackInputsByPlayer.get(playerId));
    }

    public Set<Material> getPackInputExcludedNextRunSnapshot(final UUID playerId) {
        return copyMaterialSet(nextRunExcludedPackInputsByPlayer.get(playerId));
    }

    public boolean togglePackInputExcluded(final UUID playerId, final Material material) {
        return setPackInputExcluded(playerId, material, !isPackInputExcluded(playerId, material));
    }

    public boolean setPackInputExcluded(final UUID playerId, final Material material, final boolean excluded) {
        if (playerId == null || material == null) {
            return false;
        }

        Set<Material> excludedInputs = excludedPackInputsByPlayer.computeIfAbsent(
                playerId,
                ignored -> EnumSet.noneOf(Material.class)
        );

        if (excluded) {
            excludedInputs.add(material);
        } else {
            excludedInputs.remove(material);
        }

        if (excludedInputs.isEmpty()) {
            excludedPackInputsByPlayer.remove(playerId);
        }

        return excluded;
    }

    public void savePackInputExcludedPersistentAsync(final UUID playerId) {
        if (playerId == null) {
            return;
        }

        if (playerExclusionStore == null) {
            getLogger().warning("Persistent exclusion store is not available.");
            return;
        }

        playerExclusionStore.replacePersistentExclusionsAsync(
                playerId,
                getPackInputExcludedPersistentSnapshot(playerId)
        );
    }

    public boolean isAutoPackEnabledForPlayer(final UUID playerId) {
        if (playerId == null) {
            return false;
        }

        return autoPackEnabledByPlayer.getOrDefault(
                playerId,
                getConfig().getBoolean("auto_pack.default_enabled", true)
        );
    }

    public boolean toggleAutoPackEnabledForPlayer(final UUID playerId) {
        return setAutoPackEnabledForPlayer(playerId, !isAutoPackEnabledForPlayer(playerId));
    }

    public boolean setAutoPackEnabledForPlayer(final UUID playerId, final boolean enabled) {
        if (playerId == null) {
            return false;
        }

        autoPackEnabledByPlayer.put(playerId, enabled);

        if (playerExclusionStore == null) {
            getLogger().warning("Persistent exclusion store is not available.");
            return enabled;
        }

        playerExclusionStore.setAutoPackEnabledAsync(playerId, enabled);
        return enabled;
    }

    public boolean togglePackInputExcludedNextRun(final UUID playerId, final Material material) {
        return setPackInputExcludedNextRun(playerId, material, !isPackInputExcludedNextRun(playerId, material));
    }

    public boolean setPackInputExcludedNextRun(final UUID playerId, final Material material, final boolean excluded) {
        if (playerId == null || material == null) {
            return false;
        }

        Set<Material> excludedInputs = nextRunExcludedPackInputsByPlayer.computeIfAbsent(
                playerId,
                ignored -> EnumSet.noneOf(Material.class)
        );

        if (excludedInputs.contains(material)) {
            if (!excluded) {
                excludedInputs.remove(material);
            }
        } else if (excluded) {
            excludedInputs.add(material);
        }

        if (excludedInputs.isEmpty()) {
            nextRunExcludedPackInputsByPlayer.remove(playerId);
        }

        return excluded;
    }

    public void clearPackInputExcludedNextRun(final UUID playerId, final Material material) {
        if (playerId == null || material == null) {
            return;
        }

        Set<Material> excludedInputs = nextRunExcludedPackInputsByPlayer.get(playerId);
        if (excludedInputs == null) {
            return;
        }

        excludedInputs.remove(material);
        if (excludedInputs.isEmpty()) {
            nextRunExcludedPackInputsByPlayer.remove(playerId);
        }
    }

    public void clearAllPackInputsExcludedNextRun(final UUID playerId) {
        if (playerId == null) {
            return;
        }

        nextRunExcludedPackInputsByPlayer.remove(playerId);
    }

    public Set<Material> consumePackInputsExcludedNextRun(final UUID playerId) {
        Set<Material> queued = nextRunExcludedPackInputsByPlayer.remove(playerId);
        return queued == null ? Set.of() : queued;
    }

    public boolean replacePackInputExcludedPersistent(
            final UUID playerId,
            final Set<Material> materials
    ) {
        if (playerId == null) {
            return false;
        }

        Set<Material> sanitized = sanitizeMaterialSet(materials);

        if (sanitized.isEmpty()) {
            excludedPackInputsByPlayer.remove(playerId);
        } else {
            excludedPackInputsByPlayer.put(playerId, sanitized);
        }

        return true;
    }

    public void replacePackInputExcludedNextRun(
            final UUID playerId,
            final Set<Material> materials
    ) {
        if (playerId == null) {
            return;
        }

        Set<Material> sanitized = sanitizeMaterialSet(materials);
        if (sanitized.isEmpty()) {
            nextRunExcludedPackInputsByPlayer.remove(playerId);
        } else {
            nextRunExcludedPackInputsByPlayer.put(playerId, sanitized);
        }
    }

    private Set<Material> copyMaterialSet(final Set<Material> materials) {
        if (materials == null || materials.isEmpty()) {
            return EnumSet.noneOf(Material.class);
        }

        return EnumSet.copyOf(materials);
    }

    private Set<Material> sanitizeMaterialSet(final Set<Material> materials) {
        Set<Material> sanitized = EnumSet.noneOf(Material.class);
        if (materials == null) {
            return sanitized;
        }

        for (Material material : materials) {
            if (material != null && material.isItem()) {
                sanitized.add(material);
            }
        }

        return sanitized;
    }

    public ActivationMode getActivationMode() {
        return getActivationMode(getConfig());
    }

    private ActivationMode getActivationMode(final FileConfiguration config) {
        String rawMode = config.getString("activation.mode", "COMMAND");
        ActivationMode mode = ActivationMode.fromString(rawMode);
        if (mode == null) {
            return ActivationMode.COMMAND;
        }

        return mode;
    }

    public boolean isSmartPackerItemModeEnabled() {
        return getActivationMode() == ActivationMode.SMART_PACKER_ITEM;
    }

    public boolean isSmartPackerCommandAllowed() {
        return getConfig().getBoolean("activation.smart_packer_item.allow_command_with_item", false);
    }

    public boolean isSmartPackerCooldownModeEnabled() {
        return isSmartPackerCooldownModeEnabled(getConfig());
    }

    private boolean isSmartPackerCooldownModeEnabled(final FileConfiguration config) {
        return getActivationMode(config) == ActivationMode.SMART_PACKER_ITEM
                && config.getBoolean("activation.smart_packer_item.cooldown.enabled", false);
    }

    public int getSmartPackerCooldownSeconds() {
        return Math.max(0, getConfig().getInt("activation.smart_packer_item.cooldown.seconds", 10));
    }

    public long getSmartPackerCooldownTicks() {
        return getSmartPackerCooldownSeconds() * 20L;
    }

    public ItemStack createSmartPackerItem() {
        return createSmartPackerItem(getConfig());
    }

    private ItemStack createSmartPackerItem(final FileConfiguration config) {
        ItemStack item = new ItemStack(Material.CRAFTING_TABLE);
        updateSmartPackerItemLore(item, 0L, false, config.getBoolean("auto_pack.default_enabled", false), config);
        return item;
    }

    public boolean updateSmartPackerItemLore(final ItemStack item, final long remainingCooldownTicks) {
        return updateSmartPackerItemLore(item, remainingCooldownTicks, false);
    }

    public boolean updateSmartPackerItemLore(
            final ItemStack item, final long remainingCooldownTicks, final boolean bedrock
    ) {
        return updateSmartPackerItemLore(item, remainingCooldownTicks, bedrock,
                getConfig().getBoolean("auto_pack.default_enabled", false));
    }

    public boolean updateSmartPackerItemLore(
            final ItemStack item, final long remainingCooldownTicks, final boolean bedrock, final boolean autoPackEnabled
    ) {
        return updateSmartPackerItemLore(item, remainingCooldownTicks, bedrock, autoPackEnabled, getConfig());
    }

    private boolean updateSmartPackerItemLore(
            final ItemStack item, final long remainingCooldownTicks, final boolean bedrock,
            final boolean autoPackEnabled, final FileConfiguration config
    ) {
        if (item == null || item.getType() != Material.CRAFTING_TABLE) {
            return false;
        }

        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }

        Component name = Component.text(DEFAULT_SMART_PACKER_NAME, NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false);

        List<Component> lore = new ArrayList<>();
        lore.add(Component.text(bedrock ? "Hold and use on a block to open actions." : "Right-click to pack now.", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text(bedrock ? "Choose Pack Chest, then use on the chest." : "Open a chest to pack that chest instead.", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));

        if (isSmartPackerCooldownModeEnabled(config)) {
            lore.add(buildSmartPackerCooldownLore(remainingCooldownTicks));
        } else if (config.getBoolean("auto_pack.enabled", false)) {
            lore.add(Component.text("Auto mode: ", NamedTextColor.GRAY)
                    .append(Component.text(autoPackEnabled ? "Enabled" : "Disabled",
                            autoPackEnabled ? NamedTextColor.GREEN : NamedTextColor.RED))
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text(bedrock
                            ? "Open SmartPacker actions to change auto mode."
                            : "Auto mode: shift-right-click to toggle.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("Auto mode packs after item pickups.", NamedTextColor.DARK_GRAY)
                    .decoration(TextDecoration.ITALIC, false));
        }

        var data = meta.getPersistentDataContainer();
        if (name.equals(meta.displayName()) && lore.equals(meta.lore())
                && meta.hasEnchantmentGlintOverride() && meta.getEnchantmentGlintOverride()
                && Byte.valueOf((byte) 1).equals(data.get(smartPackerItemKey, PersistentDataType.BYTE))) {
            return false;
        }
        meta.displayName(name);
        meta.lore(lore);
        meta.setEnchantmentGlintOverride(true);
        data.set(smartPackerItemKey, PersistentDataType.BYTE, (byte) 1);
        return item.setItemMeta(meta);
    }

    private Component buildSmartPackerCooldownLore(final long remainingCooldownTicks) {
        long seconds = Math.max(0L, (remainingCooldownTicks + 19L) / 20L);
        String cooldownText = seconds <= 0L ? "Ready" : formatCooldownSeconds(seconds);
        NamedTextColor cooldownColor = seconds <= 0L ? NamedTextColor.GREEN : NamedTextColor.YELLOW;

        return Component.text("Cooldown: ", NamedTextColor.GRAY)
                .append(Component.text(cooldownText, cooldownColor))
                .decoration(TextDecoration.ITALIC, false);
    }

    private String formatCooldownSeconds(final long seconds) {
        if (seconds < 60L) {
            return seconds + "s";
        }

        long minutes = seconds / 60L;
        long remainingSeconds = seconds % 60L;
        if (remainingSeconds == 0L) {
            return minutes + "m";
        }

        return minutes + "m " + remainingSeconds + "s";
    }

    public boolean isSmartPackerItem(final ItemStack item) {
        if (item == null || item.getType() != Material.CRAFTING_TABLE || !item.hasItemMeta()) {
            return false;
        }

        Byte marker = item.getItemMeta()
                .getPersistentDataContainer()
                .get(smartPackerItemKey, PersistentDataType.BYTE);

        return marker != null && marker == (byte) 1;
    }

    public boolean hasSmartPackerItem(final ItemStack[] contents) {
        if (contents == null) {
            return false;
        }

        for (ItemStack item : contents) {
            if (isSmartPackerItem(item)) {
                return true;
            }
        }

        return false;
    }

    public int cleanupSmartPackerItems(final Player player) {
        if (player == null || isSmartPackerItemModeEnabled()) {
            return 0;
        }

        ItemStack[] contents = player.getInventory().getContents();
        int removed = removeSmartPackerItems(contents);

        if (removed > 0) {
            player.getInventory().setContents(contents);
        }

        ItemStack cursorItem = player.getItemOnCursor();
        if (isSmartPackerItem(cursorItem)) {
            removed += cursorItem.getAmount();
            player.setItemOnCursor(null);
        }

        if (removed > 0) {
            player.updateInventory();
        }

        return removed;
    }

    public void cleanupSmartPackerItemsForOnlinePlayers() {
        if (isSmartPackerItemModeEnabled()) {
            return;
        }

        int totalRemoved = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            totalRemoved += cleanupSmartPackerItems(player);
        }

        if (totalRemoved > 0) {
            getLogger().info("Removed " + totalRemoved
                    + " leftover Smart Packer item(s) because COMMAND mode is active.");
        }
    }

    private LoadedConfig loadPluginConfig(final boolean startup) {
        Path path = getDataFolder().toPath().resolve("config.yml");
        try {
            ConfigFile original = readConfigFile(path);
            if (original == null && !startup) {
                throw new NoSuchFileException(path.toString());
            }

            YamlConfiguration defaults = readBundledConfig("config.yml");
            YamlConfiguration candidate = new YamlConfiguration();
            if (original == null) {
                candidate.options().setHeader(defaults.options().getHeader());
                candidate.options().setFooter(defaults.options().getFooter());
            } else {
                candidate.loadFromString(original.contents());
                if (candidate.getKeys(false).isEmpty()) {
                    throw new InvalidConfigurationException("The file contains no settings.");
                }
            }

            int existingVersion = original == null ? CURRENT_CONFIG_VERSION : getConfigVersion(candidate);
            boolean changed = updateConfigIfNeeded(candidate, defaults, existingVersion);
            validateConfig(candidate);

            ShapedRecipe recipe = null;
            if (getActivationMode(candidate) == ActivationMode.SMART_PACKER_ITEM) {
                recipe = createSmartPackerRecipeFromConfig(candidate);
                if (recipe == null) {
                    throw new InvalidConfigurationException("Fix activation.smart_packer_item.recipe for SMART_PACKER_ITEM mode.");
                }
            }
            // Initial discovery waits for ServerLoadEvent so recipes from other plugins are available.
            PackRecipeCatalog catalog = startup ? null : buildPackRecipeCatalog(candidate);

            if (original == null || changed) {
                writeConfigFile(path, candidate, original);
            }
            if (existingVersion < CURRENT_CONFIG_VERSION) {
                getLogger().info("Updated config.yml from version " + existingVersion
                        + " to version " + CURRENT_CONFIG_VERSION + ".");
            }
            return new LoadedConfig(candidate, recipe, catalog);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            String action = startup ? "Fix or restore the configuration and restart the server. SmartPack is disabled."
                    : "The previous settings and recipes are still active. Fix or restore the configuration and run /pack reload.";
            getLogger().log(startup ? Level.SEVERE : Level.WARNING,
                    "Could not " + (startup ? "start with " : "reload ") + path.toAbsolutePath() + ". " + action, ex);
            return null;
        }
    }

    private record LoadedConfig(FileConfiguration config, ShapedRecipe smartPackerRecipe, PackRecipeCatalog catalog) {}

    private record ConfigFile(String contents, Object fileKey, FileTime modified, boolean symbolicLink) {}

    private ConfigFile readConfigFile(final Path path) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() && !attributes.isSymbolicLink()) {
                throw new IOException("Expected a regular file or a symbolic link to a regular file.");
            }
            if (attributes.isSymbolicLink() && !Files.isRegularFile(path)) {
                throw new IOException("The config.yml symbolic link must point to a readable regular file.");
            }
            return new ConfigFile(Files.readString(path, StandardCharsets.UTF_8), attributes.fileKey(),
                    attributes.lastModifiedTime(), attributes.isSymbolicLink());
        } catch (NoSuchFileException ex) {
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            throw new IOException("Could not read config.yml.", ex);
        } catch (IOException ex) {
            throw new IOException("Could not read config.yml.", ex);
        }
    }

    private YamlConfiguration readBundledConfig(final String name) throws IOException, InvalidConfigurationException {
        try (InputStream input = getResource(name)) {
            if (input == null) {
                throw new IOException("Missing bundled " + name + " in the SmartPack JAR.");
            }
            YamlConfiguration config = new YamlConfiguration();
            config.loadFromString(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            return config;
        }
    }

    private int getConfigVersion(final FileConfiguration config) throws InvalidConfigurationException {
        Object value = config.get("config-version");
        if (value == null) {
            return 0;
        }
        if (!(value instanceof Integer version) || version < 0) {
            throw new InvalidConfigurationException("config-version must be a non-negative integer.");
        }
        if (version > CURRENT_CONFIG_VERSION) {
            throw new InvalidConfigurationException("Config version " + version + " is newer than supported version "
                    + CURRENT_CONFIG_VERSION + ". Install a compatible SmartPack release or restore an older config.yml.");
        }
        return version;
    }

    private boolean updateConfigIfNeeded(
            final FileConfiguration config, final FileConfiguration defaults, final int existingVersion
    ) throws IOException, InvalidConfigurationException {
        if (existingVersion < 18) {
            migrateBuiltInPackRecipes(config, defaults);
        }

        boolean containersMigrated = updateCraftingTableContainerSettings(config, defaults);
        boolean defaultsAdded = materializeConfigDefaults(config, defaults);
        if (existingVersion < CURRENT_CONFIG_VERSION) {
            config.set("config-version", CURRENT_CONFIG_VERSION);
        }
        config.setDefaults(defaults);
        config.options().copyDefaults(true);
        return containersMigrated || defaultsAdded || existingVersion < CURRENT_CONFIG_VERSION;
    }

    private boolean materializeConfigDefaults(final ConfigurationSection config, final ConfigurationSection defaults)
            throws InvalidConfigurationException {
        boolean changed = false;
        for (String key : defaults.getKeys(false)) {
            Object value = defaults.get(key);
            if (!config.contains(key, true)) {
                if (value instanceof ConfigurationSection) {
                    config.createSection(key);
                } else {
                    config.set(key, value);
                }
                config.setComments(key, defaults.getComments(key));
                config.setInlineComments(key, defaults.getInlineComments(key));
                changed = true;
            }
            if (value instanceof ConfigurationSection sectionDefaults) {
                ConfigurationSection section = config.getConfigurationSection(key);
                if (section == null) {
                    throw new InvalidConfigurationException(sectionDefaults.getCurrentPath() + " must be a YAML mapping.");
                }
                changed |= materializeConfigDefaults(section, sectionDefaults);
            }
        }
        return changed;
    }

    private void writeConfigFile(final Path path, final FileConfiguration config, final ConfigFile original) throws IOException {
        Path staged = null;
        try {
            if (original != null && original.symbolicLink()) {
                throw new IOException("config.yml is a symbolic link. Back it up and use a standalone file for migration.");
            }
            // The JDK's Unix attribute view exposes the link count. Windows NIO has no equivalent.
            boolean canCheckHardLinks = path.getFileSystem().supportedFileAttributeViews().contains("unix");
            if (original != null && !canCheckHardLinks) {
                getLogger().warning("This filesystem provider does not expose hard-link counts. "
                        + "Replacing config.yml can leave other hard-linked names on the old settings. "
                        + "Use a backed-up standalone config.yml for upgrades.");
            }
            Files.createDirectories(path.getParent());
            staged = Files.createTempFile(path.getParent(), "config-", ".yml.tmp");
            Files.writeString(staged, config.saveToString(), StandardCharsets.UTF_8);
            if (!Objects.equals(original, readConfigFile(path))) {
                throw new IOException("config.yml changed while SmartPack was loading it. Retry with the latest file.");
            }
            if (original != null && canCheckHardLinks
                    && (int) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS) > 1) {
                throw new IOException("config.yml has multiple hard links. Back it up and use a standalone file for migration.");
            }
            Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            if (staged != null) {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException cleanupFailure) {
                    ex.addSuppressed(cleanupFailure);
                }
            }
            throw new IOException("Could not write config.yml safely. " + ex.getMessage(), ex);
        }
    }

    private boolean updateCraftingTableContainerSettings(final FileConfiguration config, final FileConfiguration defaults) {
        String legacyPath = "requirements.crafting_table_check_containers";
        String bundlesPath = "requirements.crafting_table_check_bundles";

        if (!config.contains(legacyPath, true)) {
            return false;
        }
        if (!config.contains(bundlesPath, true)) {
            config.set(bundlesPath, config.getBoolean(legacyPath, defaults.getBoolean(bundlesPath)));
            config.setComments(bundlesPath, defaults.getComments(bundlesPath));
        }
        config.set(legacyPath, null);
        return true;
    }

    private void migrateBuiltInPackRecipes(final FileConfiguration config, final FileConfiguration defaults)
            throws IOException, InvalidConfigurationException {
        YamlConfiguration legacy = readBundledConfig("legacy-pack-defaults.yml");
        if (config.options().getHeader().equals(legacy.options().getHeader())) {
            config.options().setHeader(defaults.options().getHeader());
        }
        if (config.getComments("pack").equals(legacy.getComments("pack"))) {
            config.setComments("pack", defaults.getComments("pack"));
        }

        ConfigurationSection customRules = config.getConfigurationSection("pack");
        ConfigurationSection oldDefaults = legacy.getConfigurationSection("pack");
        if (customRules == null || oldDefaults == null) {
            return;
        }
        for (String key : oldDefaults.getKeys(false)) {
            ConfigurationSection rule = customRules.getConfigurationSection(key);
            if (rule != null && rule.getValues(false).equals(oldDefaults.getConfigurationSection(key).getValues(false))
                    && !hasPackRuleComments(customRules, key)) {
                customRules.set(key, null);
            }
        }
    }

    private boolean hasPackRuleComments(final ConfigurationSection section, final String key) {
        for (String path : List.of(key, key + ".output", key + ".ratio_in", key + ".ratio_out")) {
            if (section.getComments(path).stream().anyMatch(comment -> comment != null && !comment.isBlank())
                    || section.getInlineComments(path).stream().anyMatch(comment -> comment != null && !comment.isBlank())) {
                return true;
            }
        }
        return false;
    }

    private void validateConfig(final FileConfiguration config) throws InvalidConfigurationException {
        validateActivationMode(config);
        validateCraftingTableMode(config);
    }

    private void validateActivationMode(final FileConfiguration config) throws InvalidConfigurationException {
        Object value = config.get("activation.mode");
        if (!(value instanceof String mode) || ActivationMode.fromString(mode) == null) {
            throw new InvalidConfigurationException("Invalid activation.mode value '" + config.getString("activation.mode")
                    + "'. Set it to COMMAND or SMART_PACKER_ITEM.");
        }
    }

    private void validateCraftingTableMode(final FileConfiguration config) throws InvalidConfigurationException {
        Object value = config.get("requirements.crafting_table_mode");
        if (!(value instanceof String mode) || CraftingTableMode.fromString(mode) == null) {
            throw new InvalidConfigurationException("Invalid requirements.crafting_table_mode value '"
                    + config.getString("requirements.crafting_table_mode")
                    + "'. Set it to DISABLED, INVENTORY_ONLY, NEARBY_ONLY, or INVENTORY_OR_NEARBY.");
        }
    }

    private void reloadPackRecipes() {
        packRecipeCatalog = buildPackRecipeCatalog(getConfig());
    }

    private PackRecipeCatalog buildPackRecipeCatalog(final FileConfiguration config) {
        // The Smart Packer result carries metadata so it does not qualify as a plain-item conversion.
        return PackRecipeCatalog.load(
                config.getConfigurationSection("pack"),
                config.getBoolean("validation.warn_if_not_reversible", true),
                config.getBoolean("validation.disable_non_reversible_recipes", false),
                Bukkit.recipeIterator(),
                getLogger()
        );
    }

    private int removeSmartPackerItems(final ItemStack[] contents) {
        if (contents == null) {
            return 0;
        }

        int removed = 0;

        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (!isSmartPackerItem(item)) {
                continue;
            }

            removed += item.getAmount();
            contents[i] = null;
        }

        return removed;
    }

    private void refreshSmartPackerRecipe(final ShapedRecipe recipe) {
        unregisterSmartPackerRecipe();

        if (recipe != null) {
            Bukkit.addRecipe(recipe);
            getLogger().info("Registered Smart Packer crafting recipe.");
        }
    }

    private void unregisterSmartPackerRecipe() {
        Bukkit.removeRecipe(smartPackerRecipeKey);
    }

    private ShapedRecipe createSmartPackerRecipeFromConfig(final FileConfiguration config) {
        ConfigurationSection recipeSection = config.getConfigurationSection("activation.smart_packer_item.recipe");
        if (recipeSection == null) {
            getLogger().warning("Config warning: missing activation.smart_packer_item.recipe section.");
            return null;
        }

        List<String> shapeList = recipeSection.getStringList("shape");
        if (shapeList.isEmpty() || shapeList.size() > 3) {
            getLogger().warning("Config warning: activation.smart_packer_item.recipe.shape must contain 1 to 3 rows.");
            return null;
        }

        String[] shape = new String[shapeList.size()];
        Integer expectedWidth = null;
        Set<Character> usedKeys = new HashSet<>();

        for (int i = 0; i < shapeList.size(); i++) {
            String row = shapeList.get(i);
            if (row == null || row.isEmpty() || row.length() > 3) {
                getLogger().warning("Config warning: invalid Smart Packer recipe row '" + row
                        + "'. Each row must be 1 to 3 characters long.");
                return null;
            }

            if (expectedWidth == null) {
                expectedWidth = row.length();
            } else if (row.length() != expectedWidth) {
                getLogger().warning("Config warning: all Smart Packer recipe rows must have the same width.");
                return null;
            }

            shape[i] = row;
            for (char character : row.toCharArray()) {
                if (character != ' ') {
                    usedKeys.add(character);
                }
            }
        }

        if (usedKeys.isEmpty()) {
            getLogger().warning("Config warning: the Smart Packer recipe must use at least one ingredient.");
            return null;
        }

        ConfigurationSection ingredientsSection = recipeSection.getConfigurationSection("ingredients");
        if (ingredientsSection == null) {
            getLogger().warning("Config warning: missing activation.smart_packer_item.recipe.ingredients section.");
            return null;
        }

        ShapedRecipe recipe;
        try {
            recipe = new ShapedRecipe(smartPackerRecipeKey, createSmartPackerItem(config));
            recipe.shape(shape);
        } catch (IllegalArgumentException ex) {
            getLogger().warning("Config warning: failed to build Smart Packer recipe shape: " + ex.getMessage());
            return null;
        }

        for (char key : usedKeys) {
            String materialName = ingredientsSection.getString(String.valueOf(key));
            Material ingredient = materialName == null ? null : Material.matchMaterial(materialName);

            if (ingredient == null || ingredient.isAir() || !ingredient.isItem()) {
                getLogger().warning("Config warning: invalid Smart Packer recipe ingredient '" + key
                        + "' = '" + materialName + "'.");
                return null;
            }

            recipe.setIngredient(key, ingredient);
        }

        return recipe;
    }

}

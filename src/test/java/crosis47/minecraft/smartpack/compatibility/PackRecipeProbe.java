package crosis47.minecraft.smartpack.compatibility;

import crosis47.minecraft.smartpack.ActivationMode;
import crosis47.minecraft.smartpack.PackRule;
import crosis47.minecraft.smartpack.SmartPack;
import crosis47.minecraft.smartpack.commands.PackCommand;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.Plugin;

import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

final class PackRecipeProbe {
    private final Plugin owner;

    PackRecipeProbe(final Plugin owner) {
        this.owner = owner;
    }

    void registerRecipes() {
        add(new ShapedRecipe(key("pack_flint"), new ItemStack(Material.CALCITE))
                .shape("XX", "XX").setIngredient('X', Material.FLINT));
        add(reverse("unpack_flint", Material.CALCITE, Material.FLINT, 4));
        add(new ShapelessRecipe(key("duplicate_pack_flint"), new ItemStack(Material.CALCITE))
                .addIngredient(4, Material.FLINT));
        add(new ShapelessRecipe(key("pack_glowstone"), new ItemStack(Material.BASALT))
                .addIngredient(5, Material.GLOWSTONE_DUST));
        add(reverse("wrong_unpack_glowstone", Material.BASALT, Material.GLOWSTONE_DUST, 4));
        add(new ShapelessRecipe(key("pack_feather_3"), new ItemStack(Material.ANDESITE))
                .addIngredient(3, Material.FEATHER));
        add(reverse("unpack_feather_3", Material.ANDESITE, Material.FEATHER, 3));
        add(new ShapelessRecipe(key("pack_feather_4"), new ItemStack(Material.DIORITE))
                .addIngredient(4, Material.FEATHER));
        add(reverse("unpack_feather_4", Material.DIORITE, Material.FEATHER, 4));
        add(new ShapelessRecipe(key("grouped_pack_shards"), ItemStack.of(Material.TUFF))
                .addIngredient(new RecipeChoice.MaterialChoice(Material.PRISMARINE_SHARD, Material.NAUTILUS_SHELL))
                .addIngredient(2, Material.PRISMARINE_SHARD));
        add(new ShapelessRecipe(key("grouped_unpack_tuff"), ItemStack.of(Material.PRISMARINE_SHARD, 3))
                .addIngredient(new RecipeChoice.MaterialChoice(Material.TUFF, Material.DRIPSTONE_BLOCK)));
        addPair("tuff", Material.TUFF, Material.CRYING_OBSIDIAN, 2);

        addPair("cycle_bowl", Material.BOWL, Material.BRICK, 2);
        addPair("cycle_brick", Material.BRICK, Material.CLAY_BALL, 2);
        addPair("cycle_clay", Material.CLAY_BALL, Material.BOWL, 2);

        add(new ShapedRecipe(key("plain_exact_hide"), ItemStack.of(Material.ROOTED_DIRT))
                .shape("XXX").setIngredient('X', new RecipeChoice.ExactChoice(List.of(ItemStack.of(Material.RABBIT_HIDE)))));
        add(reverse("unpack_hide", Material.ROOTED_DIRT, Material.RABBIT_HIDE, 3));
        add(new ShapelessRecipe(key("pack_amethyst"), ItemStack.of(Material.SMOOTH_BASALT))
                .addIngredient(3, Material.AMETHYST_SHARD));
        add(new ShapelessRecipe(key("named_exact_reverse"), ItemStack.of(Material.AMETHYST_SHARD, 3))
                .addIngredient(new RecipeChoice.ExactChoice(List.of(named(Material.SMOOTH_BASALT)))));
        add(new ShapelessRecipe(key("named_result"), named(Material.END_STONE))
                .addIngredient(3, Material.PHANTOM_MEMBRANE));
        add(reverse("unpack_named_result", Material.END_STONE, Material.PHANTOM_MEMBRANE, 3));
        addPair("remainder", Material.MUD, Material.MILK_BUCKET, 3);

        add(new ShapelessRecipe(key("variant_forward"), ItemStack.of(Material.BLUE_WOOL)).addIngredient(2, Material.PAPER));
        add(new ShapelessRecipe(key("named_variant"), named(Material.RED_WOOL)).addIngredient(2, Material.BAMBOO));

    }

    void run(final SmartPack plugin) throws Exception {
        var configFile = plugin.getDataFolder().toPath().resolve("config.yml");
        String original = Files.readString(configFile);
        checkRule(plugin, Material.FLINT, Material.CALCITE, 4, 1);
        require(!plugin.getPackRecipes().contains("CALCITE"), "reverse recipe stays in the crafting registry");
        require(!plugin.getPackRecipes().contains("GLOWSTONE_DUST"), "mismatched reverse amounts are skipped");
        require(!plugin.getPackRecipes().contains("FEATHER"), "ambiguous automatic recipe is skipped");
        checkRule(plugin, Material.PRISMARINE_SHARD, Material.TUFF, 3, 1);
        checkRule(plugin, Material.TUFF, Material.CRYING_OBSIDIAN, 2, 1);
        checkAbsent(plugin, Material.NAUTILUS_SHELL, Material.RABBIT_HIDE, Material.AMETHYST_SHARD,
                Material.PHANTOM_MEMBRANE, Material.MUD, Material.PAPER, Material.BOWL, Material.BRICK, Material.CLAY_BALL);
        YamlConfiguration legacyConfig;
        try (var reader = new InputStreamReader(plugin.getResource("legacy-pack-defaults.yml"), StandardCharsets.UTF_8)) {
            legacyConfig = YamlConfiguration.loadConfiguration(reader);
        }
        var previousDefaults = legacyConfig.getConfigurationSection("pack");
        for (String name : previousDefaults.getKeys(false)) {
            checkRule(plugin, Material.valueOf(name), Material.valueOf(previousDefaults.getString(name + ".output")),
                    previousDefaults.getInt(name + ".ratio_in"), previousDefaults.getInt(name + ".ratio_out"));
        }

        try {
            var config = new YamlConfiguration();
            config.loadFromString(original);
            int currentVersion = config.getInt("config-version");
            config.set("config-version", 17);
            config.set("activation.mode", null);
            config.set("requirements.crafting_table_mode", null);
            config.set("pack", null);
            config.set("requirements.crafting_table_check_bundles", null);
            config.set("requirements.crafting_table_check_shulker_boxes", null);
            config.set("requirements.crafting_table_check_containers", true);
            config.set("validation.warn_if_not_reversible", false);
            config.createSection("pack.IRON_INGOT", Map.of("output", "IRON_BLOCK", "ratio_in", 9, "ratio_out", 1));
            config.createSection("pack.GOLD_INGOT", Map.of("output", "GOLD_BLOCK", "ratio_in", 9, "ratio_out", 1));
            config.setComments("pack.GOLD_INGOT", List.of("Keep this as an explicit override."));
            config.createSection("pack.FLINT", Map.of("output", "COBBLESTONE", "ratio_in", 3, "ratio_out", 1));
            config.createSection("pack.FEATHER", Map.of("output", "DIORITE", "ratio_in", 4, "ratio_out", 1));
            config.createSection("pack.IRON_BLOCK", Map.of("output", "IRON_INGOT", "ratio_in", 1, "ratio_out", 9));
            config.options().setHeader(legacyConfig.options().getHeader());
            config.setComments("pack", legacyConfig.getComments("pack"));
            config.save(configFile.toFile());
            require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pack reload"), "pack recipe reload command");

            require(plugin.getConfig().getInt("config-version") == currentVersion, "legacy config upgraded");
            require(!plugin.getConfig().contains("pack.IRON_INGOT"), "redundant old default removed on upgrade");
            require(plugin.getConfig().contains("pack.GOLD_INGOT"), "annotated old rule kept on upgrade");
            String migratedConfig = Files.readString(configFile);
            var savedConfig = new YamlConfiguration();
            savedConfig.loadFromString(migratedConfig);
            require("COMMAND".equals(savedConfig.getString("activation.mode"))
                            && "NEARBY_ONLY".equals(savedConfig.getString("requirements.crafting_table_mode"))
                            && plugin.getActivationMode() == ActivationMode.COMMAND
                            && "NEARBY_ONLY".equals(plugin.getConfig().getString("requirements.crafting_table_mode")),
                    "omitted modes use the bundled defaults in the migrated file and live settings");
            require(migratedConfig.contains("Reversible compression recipes are discovered")
                    && migratedConfig.contains("SECTION 09: CUSTOM PACK RECIPES")
                    && migratedConfig.contains("Keep this as an explicit override."), "bundled and custom recipe comments kept on upgrade");
            require(plugin.getConfig().getBoolean("requirements.crafting_table_check_bundles")
                    && !plugin.getConfig().getBoolean("requirements.crafting_table_check_shulker_boxes")
                    && !migratedConfig.contains("crafting_table_check_containers")
                    && migratedConfig.contains("Count crafting tables inside carried bundles")
                    && migratedConfig.contains("Count crafting tables inside carried shulker boxes"),
                    "legacy combined option enables bundles only and adds both option comments");
            checkRule(plugin, Material.FLINT, Material.COBBLESTONE, 3, 1);
            checkRule(plugin, Material.FEATHER, Material.DIORITE, 4, 1);
            checkRule(plugin, Material.IRON_BLOCK, Material.IRON_INGOT, 1, 9);
            require(!plugin.getPackRecipes().contains("IRON_INGOT"), "discovered recipe cannot close a custom cycle");

            YamlConfiguration edited = new YamlConfiguration();
            edited.loadFromString(migratedConfig);
            edited.set("requirements.crafting_table_check_containers", true);
            edited.set("requirements.crafting_table_check_bundles", false);
            edited.set("requirements.crafting_table_check_shulker_boxes", true);
            edited.setComments("requirements.crafting_table_check_shulker_boxes", List.of("Local shulker preference."));
            edited.set("requirements.crafting_table_range", null);
            edited.save(configFile.toFile());
            require(plugin.tryReloadPluginConfig(), "current config with missing defaults and legacy settings reloads");
            String materialized = Files.readString(configFile);
            require(!plugin.getConfig().getBoolean("requirements.crafting_table_check_bundles")
                    && plugin.getConfig().getBoolean("requirements.crafting_table_check_shulker_boxes")
                    && !materialized.contains("crafting_table_check_containers")
                    && materialized.contains("Local shulker preference.")
                    && materialized.contains("Search radius for nearby crafting tables")
                    && materialized.contains("crafting_table_range: 5"),
                    "explicit container choices win and missing current defaults are saved with comments");

            plugin.getConfig().set("pack.FLINT", null);
            plugin.saveConfig();
            require(plugin.tryReloadPluginConfig(), "saved recipe removal reloads");
            checkRule(plugin, Material.FLINT, Material.CALCITE, 4, 1);
            require(Bukkit.removeRecipe(key("unpack_flint")), "remove registered reverse recipe");
            require(plugin.tryReloadPluginConfig(), "reload after changing server recipes succeeds");
            require(!plugin.getPackRecipes().contains("FLINT"), "reload forgets recipes that lost their reverse");
            checkEffectiveRules(plugin, configFile, original);
            checkPackingBounds(plugin);
        } finally {
            Files.writeString(configFile, original);
            require(plugin.tryReloadPluginConfig(), "restore original recipe config");
        }
        owner.getLogger().info("PASS: recipe discovery, effective rule validation, live writes, migration, and reload");
    }

    private void checkEffectiveRules(final SmartPack plugin, final Path configFile, final String original) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString(original);
        config.set("requirements.crafting_table_mode", "DISABLED");
        config.set("inventory_full.include_nearby_pickups", false);
        config.set("pack", null);
        custom(config, "STRING", "COARSE_DIRT", 2, 1);
        custom(config, "minecraft:leather", "minecraft:string", 1, 4);
        custom(config, "PRISMARINE_SHARD", "TUFF", 3, 1);
        custom(config, "RABBIT_HIDE", "ROOTED_DIRT", 3, 1);
        custom(config, "PAPER", "BLUE_WOOL", 2, 1);
        custom(config, "BAMBOO", "RED_WOOL", 2, 1);
        custom(config, "AMETHYST_SHARD", "SMOOTH_BASALT", 3, 1);
        custom(config, "PHANTOM_MEMBRANE", "END_STONE", 3, 1);
        custom(config, "MUD", "MILK_BUCKET", 3, 1);
        custom(config, "EMERALD", "EMERALD", 2, 1);
        custom(config, "BONE_MEAL", "ROTTEN_FLESH", 1, 2);
        custom(config, "ROTTEN_FLESH", "SPIDER_EYE", 1, 2);
        custom(config, "SPIDER_EYE", "BONE_MEAL", 1, 2);
        custom(config, "IRON_NUGGET", "IRON_INGOT", 9, 1);
        custom(config, "minecraft:iron_nugget", "GOLD_INGOT", 9, 1);
        config.set("pack.GOLD_INGOT", "not a mapping");
        custom(config, "REDSTONE", "WATER", 9, 1);
        custom(config, "WATER", "REDSTONE", 9, 1);
        custom(config, "LAPIS_LAZULI", "LAPIS_BLOCK", 0, 1);
        custom(config, "GOLD_NUGGET", "GOLD_INGOT", 9, -1);
        custom(config, "COPPER_INGOT", "COPPER_BLOCK", 9, 4_294_967_297L);
        custom(config, "GLOWSTONE_DUST", "GLOWSTONE", 4.5, 1);

        List<String> diagnostics = new ArrayList<>();
        Handler capture = new Handler() {
            @Override public void publish(final LogRecord record) { diagnostics.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        plugin.getLogger().addHandler(capture);
        try {
            config.save(configFile.toFile());
            require(plugin.tryReloadPluginConfig(), "catalog loads alongside invalid custom definitions");
            checkRule(plugin, Material.LEATHER, Material.STRING, 1, 4);
            checkRule(plugin, Material.STRING, Material.COARSE_DIRT, 2, 1);
            checkRule(plugin, Material.AMETHYST_SHARD, Material.SMOOTH_BASALT, 3, 1);
            checkAbsent(plugin, Material.EMERALD, Material.BONE_MEAL, Material.ROTTEN_FLESH, Material.SPIDER_EYE,
                    Material.IRON_NUGGET, Material.REDSTONE, Material.WATER, Material.GOLD_INGOT,
                    Material.LAPIS_LAZULI, Material.GOLD_NUGGET, Material.COPPER_INGOT, Material.GLOWSTONE_DUST);
            require(diagnostics.stream().filter(msg -> msg.contains("multiple keys identify it")
                            && msg.contains("[IRON_NUGGET, minecraft:iron_nugget]")).count() == 1,
                    "duplicate aliases are reported once in deterministic order");
            require(diagnostics.stream().anyMatch(msg -> msg.contains("3 AMETHYST_SHARD -> 1 SMOOTH_BASALT")
                            && msg.contains("no exact plain-item round trip")), "advisory warning describes the effective override");

            Inventory inventory = Bukkit.createInventory(null, 27);
            inventory.addItem(ItemStack.of(Material.LEATHER, 2), ItemStack.of(Material.PRISMARINE_SHARD, 6));
            packInventory(plugin, inventory);
            require(Arrays.stream(inventory.getContents()).filter(stack -> stack != null).toList().containsAll(
                            List.of(ItemStack.of(Material.COARSE_DIRT, 4), ItemStack.of(Material.CRYING_OBSIDIAN)))
                            && Arrays.stream(inventory.getContents()).filter(stack -> stack != null).count() == 2,
                    "custom expanding and discovered chains reach their final outputs");

            config.set("validation.disable_non_reversible_recipes", true);
            custom(config, "TUFF", "COBBLESTONE", 2, 1);
            config.save(configFile.toFile());
            require(plugin.tryReloadPluginConfig(), "catalog reload applies the disable policy");
            checkRule(plugin, Material.PRISMARINE_SHARD, Material.TUFF, 3, 1);
            checkRule(plugin, Material.RABBIT_HIDE, Material.ROOTED_DIRT, 3, 1);
            checkRule(plugin, Material.PAPER, Material.BLUE_WOOL, 2, 1);
            require(plugin.getDisabledPackInputs().containsAll(Set.of(Material.AMETHYST_SHARD, Material.PHANTOM_MEMBRANE,
                    Material.MUD, Material.BAMBOO, Material.LEATHER, Material.STRING, Material.TUFF)),
                    "disabled set includes unsafe round trips");
            checkAbsent(plugin, Material.AMETHYST_SHARD, Material.PHANTOM_MEMBRANE, Material.MUD, Material.BAMBOO,
                    Material.LEATHER, Material.STRING, Material.TUFF);

            inventory.clear();
            inventory.addItem(ItemStack.of(Material.AMETHYST_SHARD, 3), ItemStack.of(Material.PHANTOM_MEMBRANE, 3),
                    ItemStack.of(Material.MUD, 3), ItemStack.of(Material.BAMBOO, 2), ItemStack.of(Material.TUFF, 2));
            ItemStack[] before = inventory.getContents();
            AtomicInteger writes = new AtomicInteger();
            Inventory observed = (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(),
                    new Class<?>[]{Inventory.class}, (proxy, method, args) -> {
                        if (method.getName().equals("setStorageContents")) {
                            writes.incrementAndGet();
                        }
                        return method.invoke(inventory, args);
                    });
            int diagnosticsAfterReload = diagnostics.size();
            packInventory(plugin, observed);
            require(writes.get() == 0 && Arrays.equals(before, inventory.getContents()),
                    "disabled rules cannot reach live inventory writes");
            require(diagnostics.size() == diagnosticsAfterReload, "packing does not repeat catalog diagnostics");

            inventory.clear();
            inventory.addItem(ItemStack.of(Material.PAPER, 2));
            packInventory(plugin, inventory);
            require(ItemStack.of(Material.BLUE_WOOL).equals(inventory.getItem(0)),
                    "the explicit plain forward variant rule remains usable under the disable policy");

            Files.writeString(configFile, original);
            require(plugin.tryReloadPluginConfig(), "clean reload after rejecting custom rules");
            checkRule(plugin, Material.IRON_NUGGET, Material.IRON_INGOT, 9, 1);
            checkRule(plugin, Material.TUFF, Material.CRYING_OBSIDIAN, 2, 1);
            checkAbsent(plugin, Material.RABBIT_HIDE, Material.PAPER, Material.LEATHER);
            require(plugin.getDisabledPackInputs().isEmpty(), "clean catalog forgets previously disabled inputs");
        } finally {
            plugin.getLogger().removeHandler(capture);
        }
    }

    private static void packInventory(final SmartPack plugin, final Inventory inventory) throws Exception {
        PackCommand handler = new PackCommand(plugin);
        UUID id = UUID.fromString("1bbca7a5-936d-4132-93ae-3f7506362a18");
        Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getUniqueId")) {
                        return id;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        Object state = method(PackCommand.class, "getCraftingRequirementState", Player.class).invoke(handler, player);
        Class<?> executionType = Class.forName(PackCommand.class.getName() + "$PackExecution");
        var execution = executionType.getDeclaredConstructor();
        execution.setAccessible(true);
        Class<?> requestType = Class.forName(PackCommand.class.getName() + "$PackRequest");
        Object request = method(requestType, "command").invoke(null);
        method(PackCommand.class, "pack", Player.class, Inventory.class, state.getClass(), executionType, requestType)
                .invoke(handler, player, inventory, state, execution.newInstance(), request);
    }

    private void checkPackingBounds(final SmartPack plugin) throws Exception {
        Method calculate = method(PackCommand.class, "simulatePacking", ItemStack[].class, int.class, PackRule.class);
        PackRule expanding = new PackRule(Material.STICK, Material.DIAMOND, 1, Integer.MAX_VALUE);
        ItemStack[] contents = {ItemStack.of(Material.STICK, 2), ItemStack.of(Material.DIAMOND, 1)};
        Object amounts = calculate.invoke(null, contents, 16, expanding);
        require((long) method(amounts.getClass(), "outputProduced").invoke(amounts) == 4_294_967_294L
                        && (int) method(amounts.getClass(), "additionalSlotsNeeded").invoke(amounts) == 268_435_454,
                "output above the integer range is calculated before allocating stacks and respects slot capacity");
        require(contents[0].getAmount() == 2 && contents[1].getAmount() == 1, "capacity calculation leaves input unchanged");

        Method multiply = method(PackCommand.class, "multiplyCount", long.class, int.class);
        require((long) multiply.invoke(null, Long.MAX_VALUE, 2) == Long.MAX_VALUE,
                "estimates saturate instead of overflowing the long range");
        Inventory inventory = Bukkit.createInventory(null, 9);
        inventory.setMaxStackSize(16);
        inventory.setItem(0, ItemStack.of(Material.STICK, 2));
        PackCommand handler = new PackCommand(plugin);
        Method attempt = method(PackCommand.class, "tryPack", Inventory.class, PackRule.class);
        ItemStack[] before = inventory.getContents();
        attempt.invoke(handler, inventory, expanding);
        require(Arrays.equals(before, inventory.getContents()), "oversized expansion leaves live inventory unchanged");
        attempt.invoke(handler, inventory, new PackRule(Material.STICK, Material.DIAMOND, 1, 20));
        require(inventory.getItem(0).getAmount() == 16 && inventory.getItem(1).getAmount() == 16
                && inventory.getItem(2).getAmount() == 8, "a fitting expansion uses the inventory stack limit");
        owner.getLogger().info("PASS: packing bounds for expanding ratios and inventory capacity");
    }

    private static Method method(final Class<?> type, final String name, final Class<?>... parameters) throws Exception {
        Method method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static void custom(final YamlConfiguration config, final String input, final String output,
                               final Number ratioIn, final Number ratioOut) {
        config.createSection("pack." + input, Map.of("output", output, "ratio_in", ratioIn, "ratio_out", ratioOut));
    }

    private void addPair(final String label, final Material input, final Material output, final int amount) {
        add(new ShapelessRecipe(key("pack_" + label), ItemStack.of(output)).addIngredient(amount, input));
        add(reverse("unpack_" + label, output, input, amount));
    }

    private static ItemStack named(final Material material) {
        ItemStack item = ItemStack.of(material);
        item.editMeta(meta -> meta.displayName(Component.text("Recipe fixture")));
        return item;
    }

    private static void checkAbsent(final SmartPack plugin, final Material... materials) {
        for (Material material : materials) {
            require(!plugin.getPackRecipes().contains(material.name()), material + " must be absent from the catalog");
        }
    }

    private NamespacedKey key(final String name) {
        return new NamespacedKey(owner, name);
    }

    private ShapelessRecipe reverse(final String name, final Material input, final Material output, final int count) {
        return new ShapelessRecipe(key(name), new ItemStack(output, count)).addIngredient(input);
    }

    private void add(final Recipe recipe) {
        require(Bukkit.addRecipe(recipe), "register discovery fixture " + recipe.getResult());
    }

    private static void checkRule(
            final SmartPack plugin, final Material input, final Material output, final int ratioIn, final int ratioOut
    ) {
        var rule = plugin.getPackRecipes().getConfigurationSection(input.name());
        require(rule != null && output.name().equals(rule.getString("output"))
                && ratioIn == rule.getInt("ratio_in") && ratioOut == rule.getInt("ratio_out"),
                "expected " + ratioIn + " " + input + " -> " + ratioOut + " " + output);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

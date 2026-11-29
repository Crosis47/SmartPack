package crosis47.minecraft.smartpack.compatibility;

import crosis47.minecraft.smartpack.SmartPack;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.Plugin;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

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
    }

    void run(final SmartPack plugin) throws Exception {
        var configFile = plugin.getDataFolder().toPath().resolve("config.yml");
        String original = Files.readString(configFile);
        checkRule(plugin, Material.FLINT, Material.CALCITE, 4, 1);
        require(!plugin.getPackRecipes().contains("CALCITE"), "reverse recipe stays in the crafting registry");
        require(!plugin.getPackRecipes().contains("GLOWSTONE_DUST"), "mismatched reverse amounts are skipped");
        require(!plugin.getPackRecipes().contains("FEATHER"), "ambiguous automatic recipe is skipped");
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
            var config = plugin.getConfig();
            config.set("config-version", 17);
            config.set("pack", null);
            config.set("validation.warn_if_not_reversible", false);
            config.createSection("pack.IRON_INGOT", Map.of("output", "IRON_BLOCK", "ratio_in", 9, "ratio_out", 1));
            config.createSection("pack.GOLD_INGOT", Map.of("output", "GOLD_BLOCK", "ratio_in", 9, "ratio_out", 1));
            config.setComments("pack.GOLD_INGOT", List.of("Keep this as an explicit override."));
            config.createSection("pack.FLINT", Map.of("output", "COBBLESTONE", "ratio_in", 3, "ratio_out", 1));
            config.createSection("pack.FEATHER", Map.of("output", "DIORITE", "ratio_in", 4, "ratio_out", 1));
            config.createSection("pack.IRON_BLOCK", Map.of("output", "IRON_INGOT", "ratio_in", 1, "ratio_out", 9));
            config.options().setHeader(legacyConfig.options().getHeader());
            config.setComments("pack", legacyConfig.getComments("pack"));
            plugin.saveConfig();
            require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pack reload"), "pack recipe reload command");

            require(!plugin.getConfig().contains("pack.IRON_INGOT"), "redundant old default removed on upgrade");
            require(plugin.getConfig().contains("pack.GOLD_INGOT"), "annotated old rule kept on upgrade");
            String migratedConfig = Files.readString(configFile);
            require(migratedConfig.contains("Reversible compression recipes are discovered")
                    && migratedConfig.contains("SECTION 09: CUSTOM PACK RECIPES"), "old bundled comments updated on upgrade");
            checkRule(plugin, Material.FLINT, Material.COBBLESTONE, 3, 1);
            checkRule(plugin, Material.FEATHER, Material.DIORITE, 4, 1);
            checkRule(plugin, Material.IRON_BLOCK, Material.IRON_INGOT, 1, 9);
            require(!plugin.getPackRecipes().contains("IRON_INGOT"), "discovered recipe cannot close a custom cycle");

            plugin.getConfig().set("pack.FLINT", null);
            plugin.saveConfig();
            plugin.reloadPluginConfig();
            checkRule(plugin, Material.FLINT, Material.CALCITE, 4, 1);
            require(Bukkit.removeRecipe(key("unpack_flint")), "remove registered reverse recipe");
            plugin.reloadPluginConfig();
            require(!plugin.getPackRecipes().contains("FLINT"), "reload forgets recipes that lost their reverse");
        } finally {
            Files.writeString(configFile, original);
            plugin.reloadPluginConfig();
        }
        owner.getLogger().info("PASS: automatic recipe discovery, custom overrides, migration, and reload");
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

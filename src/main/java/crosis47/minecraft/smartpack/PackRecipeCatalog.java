package crosis47.minecraft.smartpack;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

record PackRecipeCatalog(ConfigurationSection rules, List<PackRule> effectiveRules, Set<Material> disabledInputs) {

    static PackRecipeCatalog load(
            final ConfigurationSection customRules,
            final boolean warnIfNotReversible,
            final boolean disableNonReversible,
            final Iterator<Recipe> serverRecipes,
            final Logger logger
    ) {
        Set<PackRule> plainConversions = new HashSet<>();
        Set<PackRule> discoverableConversions = new HashSet<>();
        serverRecipes.forEachRemaining(recipe -> collectConversions(recipe, plainConversions, discoverableConversions));

        Map<Material, List<String>> customKeys = collectCustomKeys(customRules, logger);
        Set<Material> disabledInputs = EnumSet.noneOf(Material.class);
        Map<Material, PackRule> custom = new LinkedHashMap<>();
        for (var entry : customKeys.entrySet()) {
            Material input = entry.getKey();
            List<String> keys = entry.getValue();
            if (keys.size() != 1) {
                logger.warning("Skipping custom pack recipes for " + input + " because multiple keys identify it: "
                        + keys.stream().sorted().toList() + ". Keep only one definition.");
                continue;
            }

            PackRule rule = readCustomRule(customRules, keys.getFirst(), input, logger);
            if (rule == null) {
                continue;
            }

            if (!plainConversions.contains(rule) || !plainConversions.contains(rule.reverse())) {
                boolean variantAllowed = plainConversions.contains(rule) && isSupportedVariantOutput(rule.output());
                boolean disabled = disableNonReversible && !variantAllowed;
                if (warnIfNotReversible || disabled) {
                    String action = variantAllowed ? " The custom variant exception allows this conversion."
                            : disabled ? " The conversion is disabled." : "";
                    logger.warning("Custom pack recipe " + rule.ratioIn() + " " + input + " -> " + rule.ratioOut()
                            + " " + rule.output() + " has no exact plain-item round trip." + action);
                }
                if (disabled) {
                    disabledInputs.add(input);
                    continue;
                }
            }
            custom.put(input, rule);
        }

        Map<Material, PackRule> effective = new LinkedHashMap<>();
        for (PackRule rule : custom.values()) {
            if (reachesInput(rule, custom)) {
                logger.warning("Skipping custom pack recipe for " + rule.input() + " because it forms a custom cycle.");
            } else {
                effective.put(rule.input(), rule);
            }
        }

        Map<Material, List<PackRule>> candidates = new EnumMap<>(Material.class);
        for (PackRule rule : discoverableConversions) {
            // A recognized configured input keeps precedence even when its definition is rejected.
            if (!customKeys.containsKey(rule.input()) && rule.ratioIn() > rule.ratioOut()
                    && discoverableConversions.contains(rule.reverse())) {
                candidates.computeIfAbsent(rule.input(), ignored -> new ArrayList<>()).add(rule);
            }
        }

        List<PackRule> discovered = new ArrayList<>();
        for (var entry : candidates.entrySet()) {
            if (entry.getValue().size() != 1) {
                logger.warning("Multiple reversible pack recipes for " + entry.getKey()
                        + ". Choose a conversion in config.yml under pack.");
            } else {
                discovered.add(entry.getValue().getFirst());
            }
        }

        // Keep valid custom edges when an automatic recipe would complete a cycle.
        Map<Material, PackRule> combined = new EnumMap<>(Material.class);
        combined.putAll(effective);
        for (PackRule rule : discovered) {
            combined.put(rule.input(), rule);
        }
        for (PackRule rule : discovered) {
            if (reachesInput(rule, combined)) {
                logger.warning("Skipping automatic pack recipe for " + rule.input() + " because it would form a cycle.");
            } else {
                effective.put(rule.input(), rule);
            }
        }

        ConfigurationSection view = new MemoryConfiguration();
        for (PackRule rule : effective.values()) {
            view.createSection(rule.input().name(), Map.of(
                    "output", rule.output().name(), "ratio_in", rule.ratioIn(), "ratio_out", rule.ratioOut()));
        }
        return new PackRecipeCatalog(view, List.copyOf(effective.values()), Set.copyOf(disabledInputs));
    }

    private static Map<Material, List<String>> collectCustomKeys(
            final ConfigurationSection customRules, final Logger logger
    ) {
        Map<Material, List<String>> keys = new LinkedHashMap<>();
        if (customRules != null) {
            for (String key : customRules.getKeys(false)) {
                Material material = Material.matchMaterial(key);
                if (!isItem(material)) {
                    logger.warning("Skipping custom pack entry '" + key + "' because its input is not an item material.");
                    continue;
                }
                keys.computeIfAbsent(material, ignored -> new ArrayList<>()).add(key);
            }
        }
        return keys;
    }

    private static PackRule readCustomRule(
            final ConfigurationSection customRules, final String key, final Material input, final Logger logger
    ) {
        ConfigurationSection section = customRules.getConfigurationSection(key);
        if (section == null) {
            logger.warning("Skipping custom pack entry '" + key + "' because it must be a mapping.");
            return null;
        }

        String outputName = section.getString("output");
        Material output = outputName == null ? null : Material.matchMaterial(outputName);
        if (!isItem(output)) {
            logger.warning("Skipping custom pack entry '" + key + "' because output '" + outputName
                    + "' is not an item material.");
            return null;
        }
        if (input == output) {
            logger.warning("Skipping custom pack entry '" + key + "' because it produces its own input.");
            return null;
        }
        if (!(section.get("ratio_in") instanceof Integer ratioIn) || ratioIn <= 0
                || !(section.get("ratio_out") instanceof Integer ratioOut) || ratioOut <= 0) {
            logger.warning("Skipping custom pack entry '" + key + "' because ratio_in and ratio_out must be positive"
                    + " integers no greater than " + Integer.MAX_VALUE + ".");
            return null;
        }
        return new PackRule(input, output, ratioIn, ratioOut);
    }

    private static boolean isItem(final Material material) {
        return material != null && !material.isAir() && material.isItem();
    }

    private static boolean reachesInput(final PackRule rule, final Map<Material, PackRule> graph) {
        Set<Material> visited = EnumSet.noneOf(Material.class);
        Material material = rule.output();
        while (visited.add(material)) {
            if (material == rule.input()) {
                return true;
            }
            PackRule next = graph.get(material);
            if (next == null) {
                return false;
            }
            material = next.output();
        }
        return false;
    }

    private static void collectConversions(
            final Recipe recipe, final Set<PackRule> plainConversions, final Set<PackRule> discoverableConversions
    ) {
        List<RecipeChoice> choices = craftingIngredients(recipe);
        if (choices.isEmpty()) {
            return;
        }

        ItemStack result = recipe.getResult();
        Material output = result.getType();
        if (!isItem(output) || result.getAmount() <= 0 || result.hasItemMeta()
                || !result.isSimilar(ItemStack.of(output))) {
            return;
        }

        Set<Material> inputs = plainMaterials(choices.getFirst());
        boolean onlyMaterialChoices = true;
        for (RecipeChoice choice : choices) {
            inputs.retainAll(plainMaterials(choice));
            if (inputs.isEmpty()) {
                return;
            }
            onlyMaterialChoices &= choice instanceof RecipeChoice.MaterialChoice;
        }
        for (Material input : inputs) {
            if (input != output && isItem(input) && input.getCraftingRemainingItem() == null) {
                PackRule rule = new PackRule(input, output, choices.size(), result.getAmount());
                plainConversions.add(rule);
                if (onlyMaterialChoices) {
                    discoverableConversions.add(rule);
                }
            }
        }
    }

    private static Set<Material> plainMaterials(final RecipeChoice choice) {
        Set<Material> materials = EnumSet.noneOf(Material.class);
        if (choice instanceof RecipeChoice.MaterialChoice materialChoice) {
            materials.addAll(materialChoice.getChoices());
        } else if (choice instanceof RecipeChoice.ExactChoice exactChoice) {
            for (ItemStack stack : exactChoice.getChoices()) {
                if (isItem(stack.getType()) && stack.isSimilar(ItemStack.of(stack.getType()))) {
                    materials.add(stack.getType());
                }
            }
        }
        return materials;
    }

    private static boolean isSupportedVariantOutput(final Material material) {
        String name = material.name();
        return name.endsWith("_WOOL")
                || name.endsWith("_CARPET")
                || name.endsWith("_BED")
                || name.endsWith("_BANNER")
                || name.endsWith("_CONCRETE")
                || name.endsWith("_CONCRETE_POWDER")
                || name.endsWith("_STAINED_GLASS")
                || name.endsWith("_STAINED_GLASS_PANE")
                || name.endsWith("_TERRACOTTA")
                || name.endsWith("_SHULKER_BOX")
                || name.endsWith("_CANDLE")
                || name.endsWith("_DYE");
    }

    static List<RecipeChoice> craftingIngredients(final Recipe recipe) {
        if (recipe instanceof ShapelessRecipe shapeless) {
            return shapeless.getChoiceList();
        }
        if (!(recipe instanceof ShapedRecipe shaped)) {
            return List.of();
        }

        Map<Character, RecipeChoice> choiceMap = shaped.getChoiceMap();
        List<RecipeChoice> ingredients = new ArrayList<>();
        for (String row : shaped.getShape()) {
            for (int column = 0; column < row.length(); column++) {
                char symbol = row.charAt(column);
                if (symbol == ' ') {
                    continue;
                }
                RecipeChoice choice = choiceMap.get(symbol);
                if (choice == null) {
                    return List.of();
                }
                ingredients.add(choice);
            }
        }
        return ingredients;
    }

}

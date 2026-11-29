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
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

record PackRecipeCatalog(ConfigurationSection rules, Set<Material> disabledInputs) {

    static PackRecipeCatalog load(
            final ConfigurationSection customRules,
            final Set<Material> disabledInputs,
            final Iterator<Recipe> serverRecipes,
            final Logger logger
    ) {
        ConfigurationSection rules = new MemoryConfiguration();
        Set<Material> customInputs = EnumSet.noneOf(Material.class);
        Map<Material, Set<Material>> outputsByInput = new EnumMap<>(Material.class);
        if (customRules != null) {
            for (String key : customRules.getKeys(false)) {
                ConfigurationSection rule = customRules.getConfigurationSection(key);
                if (rule == null) {
                    rules.set(key, customRules.get(key));
                } else {
                    rules.createSection(key, rule.getValues(false));
                }

                Material input = Material.matchMaterial(key);
                if (input == null) {
                    continue;
                }
                customInputs.add(input);
                if (rule == null || disabledInputs.contains(input)
                        || rule.getInt("ratio_in") <= 0 || rule.getInt("ratio_out") <= 0) {
                    continue;
                }
                String outputName = rule.getString("output");
                Material output = outputName == null ? null : Material.matchMaterial(outputName);
                if (output != null) {
                    outputsByInput.computeIfAbsent(input, ignored -> EnumSet.noneOf(Material.class)).add(output);
                }
            }
        }

        Set<Conversion> conversions = new LinkedHashSet<>();
        serverRecipes.forEachRemaining(recipe -> collectConversions(recipe, conversions));
        Map<Material, List<Conversion>> candidates = new EnumMap<>(Material.class);
        for (Conversion conversion : conversions) {
            if (conversion.inputCount() > conversion.outputCount() && !customInputs.contains(conversion.input())
                    && conversions.contains(conversion.reverse())) {
                candidates.computeIfAbsent(conversion.input(), ignored -> new ArrayList<>()).add(conversion);
            }
        }

        List<Conversion> discovered = new ArrayList<>();
        for (Map.Entry<Material, List<Conversion>> entry : candidates.entrySet()) {
            if (entry.getValue().size() != 1) {
                logger.warning("Multiple reversible pack recipes for " + entry.getKey()
                        + ". Choose a conversion in config.yml under pack.");
                continue;
            }
            Conversion conversion = entry.getValue().getFirst();
            outputsByInput.put(conversion.input(), Set.of(conversion.output()));
            discovered.add(conversion);
        }

        // Evaluate the complete graph before adding any automatic rule to the packing loop.
        for (Conversion conversion : discovered) {
            if (reachesInput(conversion.output(), conversion.input(), outputsByInput, EnumSet.noneOf(Material.class))) {
                logger.warning("Skipping automatic pack recipe for " + conversion.input()
                        + " because it would form a cycle.");
                continue;
            }
            rules.createSection(conversion.input().name(), Map.of(
                    "output", conversion.output().name(),
                    "ratio_in", conversion.inputCount(),
                    "ratio_out", conversion.outputCount()
            ));
        }
        return new PackRecipeCatalog(rules, Set.copyOf(disabledInputs));
    }

    private static boolean reachesInput(
            final Material material,
            final Material target,
            final Map<Material, Set<Material>> outputsByInput,
            final Set<Material> visited
    ) {
        if (material == target) {
            return true;
        }
        if (!visited.add(material)) {
            return false;
        }
        for (Material output : outputsByInput.getOrDefault(material, Set.of())) {
            if (reachesInput(output, target, outputsByInput, visited)) {
                return true;
            }
        }
        return false;
    }

    private static void collectConversions(final Recipe recipe, final Set<Conversion> conversions) {
        List<RecipeChoice> choices = craftingIngredients(recipe);
        if (choices.isEmpty()) {
            return;
        }

        Set<Material> inputs = EnumSet.noneOf(Material.class);
        if (choices.getFirst() instanceof RecipeChoice.MaterialChoice firstChoice) {
            inputs.addAll(firstChoice.getChoices());
        }
        for (RecipeChoice choice : choices) {
            if (!(choice instanceof RecipeChoice.MaterialChoice materialChoice)) {
                return;
            }
            inputs.retainAll(materialChoice.getChoices());
            if (inputs.isEmpty()) {
                return;
            }
        }

        ItemStack result = recipe.getResult();
        Material output = result.getType();
        if (output.isAir() || !output.isItem() || result.getAmount() <= 0 || result.hasItemMeta()) {
            return;
        }

        for (Material input : inputs) {
            if (input != output && !input.isAir() && input.isItem() && input.getCraftingRemainingItem() == null) {
                conversions.add(new Conversion(input, output, choices.size(), result.getAmount()));
            }
        }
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

    private record Conversion(Material input, Material output, int inputCount, int outputCount) {
        private Conversion reverse() {
            return new Conversion(output, input, outputCount, inputCount);
        }
    }
}

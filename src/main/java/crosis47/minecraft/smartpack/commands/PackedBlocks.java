package crosis47.minecraft.smartpack.commands;

import crosis47.minecraft.smartpack.SmartPack;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;

/** Tracks only new output still present after chained recipes and inventory settling. */
final class PackedBlocks {
    private record Gain(ItemStack expected, int amount) {}
    private final Map<Integer, Gain> gains = new HashMap<>();

    void record(ItemStack[] before, ItemStack[] after) {
        for (int slot = 0; slot < after.length; slot++) {
            ItemStack old = before[slot];
            ItemStack stack = after[slot];
            Gain previous = gains.get(slot);
            if (previous != null && !previous.expected().equals(old)) {
                // The player or another plugin changed this slot between passes.
                gains.remove(slot);
                previous = null;
            }
            if (stack == null || stack.isEmpty() || !stack.getType().isBlock()) {
                gains.remove(slot);
                continue;
            }
            int existing = stack.isSimilar(old) ? old.getAmount() : 0;
            int retained = existing > 0 && previous != null ? previous.amount() : 0;
            int gain = retained + stack.getAmount() - existing;
            if (gain > 0) {
                gains.put(slot, new Gain(stack.clone(), gain));
            } else {
                gains.remove(slot);
            }
        }
    }

    void deposit(SmartPack plugin, Player player) {
        if (gains.isEmpty()) return;
        var nexus = Bukkit.getPluginManager().getPlugin("BlockNexus");
        if (nexus == null || !nexus.isEnabled()) return;

        ItemStack[] live = player.getInventory().getStorageContents();
        Map<Material, int[]> offers = new EnumMap<>(Material.class);
        gains.forEach((slot, gain) -> {
            if (slot < live.length && gain.expected().equals(live[slot])) {
                offers.computeIfAbsent(gain.expected().getType(), key -> new int[live.length])[slot] = gain.amount();
            }
        });
        // Only Bukkit types cross the optional plugin boundary. Nexus owns removal and credit.
        try {
            var absorb = nexus.getClass().getMethod("absorbPackedBlocks", Player.class, Material.class, int[].class);
            for (var offer : offers.entrySet()) {
                absorb.invoke(nexus, player, offer.getKey(), offer.getValue());
            }
        } catch (NoSuchMethodException ignored) {
            // Older BlockNexus installations keep normal inventory packing.
        } catch (ReflectiveOperationException failure) {
            plugin.getLogger().log(Level.WARNING, "BlockNexus could not process packed blocks", failure);
        }
    }
}

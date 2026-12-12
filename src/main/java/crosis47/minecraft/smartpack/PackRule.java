package crosis47.minecraft.smartpack;

import org.bukkit.Material;

public record PackRule(Material input, Material output, int ratioIn, int ratioOut) {
    PackRule reverse() {
        return new PackRule(output, input, ratioOut, ratioIn);
    }
}

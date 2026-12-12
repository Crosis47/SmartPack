package crosis47.minecraft.smartpack.compatibility;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.OptionalInt;

/** Opens the vanilla chest menu, including locks, obstruction and Paper's InventoryOpenEvent. */
public final class PaperChestOpener {
    private final Constructor<?> blockPosition;
    private final Method getWorldHandle;
    private final Method getPlayerHandle;
    private final Method getBlockState;
    private final Method getMenuProvider;
    private final Method openMenu;
    private final Method mayInteract;

    public PaperChestOpener() throws ReflectiveOperationException {
        // Paper uses Mojang names at runtime. Bukkit's openInventory(Inventory) bypasses lock checks.
        Class<?> position = Class.forName("net.minecraft.core.BlockPos");
        Class<?> level = Class.forName("net.minecraft.world.level.Level");
        Class<?> state = Class.forName("net.minecraft.world.level.block.state.BlockState");
        Class<?> menuProvider = Class.forName("net.minecraft.world.MenuProvider");
        blockPosition = position.getConstructor(int.class, int.class, int.class);
        getWorldHandle = Class.forName("org.bukkit.craftbukkit.CraftWorld").getMethod("getHandle");
        getPlayerHandle = Class.forName("org.bukkit.craftbukkit.entity.CraftPlayer").getMethod("getHandle");
        getBlockState = level.getMethod("getBlockState", position);
        getMenuProvider = state.getMethod("getMenuProvider", level, position);
        Class<?> serverPlayer = Class.forName("net.minecraft.server.level.ServerPlayer");
        openMenu = serverPlayer.getMethod("openMenu", menuProvider);
        mayInteract = serverPlayer.getMethod("mayInteract", getWorldHandle.getReturnType(), position);
    }

    public boolean open(final Player player, final Block block) throws ReflectiveOperationException {
        Object position = blockPosition.newInstance(block.getX(), block.getY(), block.getZ());
        Object level = getWorldHandle.invoke(block.getWorld());
        Object serverPlayer = getPlayerHandle.invoke(player);
        if (!(boolean) mayInteract.invoke(serverPlayer, level, position)) {
            return false;
        }
        Object state = getBlockState.invoke(level, position);
        Object provider = getMenuProvider.invoke(state, level, position);
        return provider != null && ((OptionalInt) openMenu.invoke(serverPlayer, provider)).isPresent();
    }
}

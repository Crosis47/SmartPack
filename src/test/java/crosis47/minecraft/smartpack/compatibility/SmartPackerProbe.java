package crosis47.minecraft.smartpack.compatibility;

import crosis47.minecraft.smartpack.SmartPack;
import crosis47.minecraft.smartpack.commands.PackCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static crosis47.minecraft.smartpack.compatibility.CompatibilityProbe.makeDoubleChest;
import static crosis47.minecraft.smartpack.compatibility.CompatibilityProbe.packed;
import static crosis47.minecraft.smartpack.compatibility.CompatibilityProbe.seed;
import static crosis47.minecraft.smartpack.compatibility.CompatibilityProbe.snapshot;

/** Real menu events and scheduler callbacks with a simulated player; not a Bedrock-client test. */
final class SmartPackerProbe {
    private final JavaPlugin owner;
    private final SmartPack plugin;
    private final UUID playerId = UUID.fromString("742139be-01a8-4c57-a745-52474c050011");
    private final List<String> messages = new ArrayList<>();
    private final Set<String> permissions = new HashSet<>(Set.of("smartpack.use", "smartpack.chest", "smartpack.auto"));
    private final Inventory storage = Bukkit.createInventory(null, 36);
    private final PlayerInventory inventory;
    private Player player;
    private final Block target = Bukkit.getWorlds().getFirst().getBlockAt(0, 0, 0);
    private Location playerLocation = target.getLocation();
    private final List<Runnable> steps = new ArrayList<>();
    private InventoryView view;
    private PackCommand handler;
    private int opens;
    private boolean connected = true;
    private ItemStack cursor = new ItemStack(Material.AIR);
    private int slotWrites;
    private int cursorWrites;
    private int refreshes;
    private Object followUpTick;
    private ItemStack[] chestBefore;
    private ItemStack[] otherBefore;
    private ItemStack[] storageBefore;

    SmartPackerProbe(final JavaPlugin owner, final SmartPack plugin) {
        this.owner = owner;
        this.plugin = plugin;
        inventory = (PlayerInventory) Proxy.newProxyInstance(PlayerInventory.class.getClassLoader(),
                new Class<?>[]{PlayerInventory.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getStorageContents", "getContents" -> storage.getContents();
                    case "setStorageContents", "setContents" -> { storage.setContents((ItemStack[]) args[0]); yield null; }
                    case "getItem" -> storage.getItem((int) args[0]);
                    case "setItem" -> { slotWrites++; storage.setItem((int) args[0], (ItemStack) args[1]); yield null; }
                    case "getSize" -> 36;
                    case "getMaxStackSize" -> storage.getMaxStackSize();
                    default -> throw new UnsupportedOperationException("Unexpected inventory call: " + method);
                });
        player = createPlayer();
        view = createView(Bukkit.createInventory(null, 9));
    }

    private Player createPlayer() {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "isOnline" -> true;
                    case "isConnected" -> connected;
                    case "hasPermission" -> permissions.contains(args[0]);
                    case "getWorld" -> playerLocation.getWorld();
                    case "getGameMode" -> GameMode.SURVIVAL;
                    case "getInventory" -> inventory;
                    case "getOpenInventory" -> view;
                    case "openInventory" -> { opens++; yield view = createView((Inventory) args[0]); }
                    case "closeInventory" -> { view = createView(Bukkit.createInventory(null, 9)); yield null; }
                    case "getItemOnCursor" -> cursor;
                    case "setItemOnCursor" -> { cursorWrites++; cursor = (ItemStack) args[0]; yield null; }
                    case "updateInventory" -> { refreshes++; yield null; }
                    case "getLocation" -> playerLocation.clone();
                    case "getNearbyEntities" -> List.of();
                    case "getAttribute" -> null;
                    case "rayTraceBlocks" -> new RayTraceResult(target.getLocation().toVector(), target, BlockFace.UP);
                    case "sendMessage", "sendActionBar" -> {
                        messages.add(args[0] instanceof Component c ? PlainTextComponentSerializer.plainText().serialize(c) : args[0].toString());
                        yield null;
                    }
                    case "hashCode" -> playerId.hashCode();
                    case "equals" -> proxy == args[0];
                    case "toString" -> "SmartPacker test player";
                    default -> throw new UnsupportedOperationException("Unexpected player call: " + method);
                });
    }

    void run(final Consumer<Throwable> finished) throws ReflectiveOperationException {
        plugin.getConfig().set("activation.mode", "SMART_PACKER_ITEM");
        plugin.getConfig().set("activation.smart_packer_item.cooldown.enabled", false);
        plugin.getConfig().set("auto_pack.enabled", true);
        storage.setItem(0, plugin.createSmartPackerItem());
        checkLore();
        var constructor = PackCommand.class.getDeclaredConstructor(SmartPack.class, Predicate.class);
        constructor.setAccessible(true);
        PackCommand javaHandler = constructor.newInstance(plugin, (Predicate<UUID>) id -> false);
        handler = constructor.newInstance(plugin, (Predicate<UUID>) id -> true);
        checkAutoControlVisibility();
        require(!click(javaHandler, 9, ClickType.LEFT).isCancelled(), "Java left-click still moves SmartPacker");
        require(click(javaHandler, 9, ClickType.RIGHT).isCancelled(), "Java right-click still activates SmartPacker");
        require(!click(handler, 9, ClickType.LEFT).isCancelled()
                && !click(handler, 9, ClickType.RIGHT).isCancelled(), "Bedrock inventory clicks can move SmartPacker");
        require(!interact(javaHandler, EquipmentSlot.HAND, storage.getItem(0)).isCancelled(), "Java held-item use unchanged");
        require(!interact(handler, EquipmentSlot.OFF_HAND, storage.getItem(0)).isCancelled(), "offhand does not open menu");
        require(!interact(handler, EquipmentSlot.HAND, new ItemStack(Material.CRAFTING_TABLE)).isCancelled(),
                "ordinary crafting tables do not open menu");

        steps.add(() -> {
            // The Java task from above has completed before these Bedrock checks.
            messages.clear();
            require(interact(handler, EquipmentSlot.HAND, storage.getItem(0)).isCancelled(), "Bedrock use prevents placement");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> {
            require(opens == 1 && view.getTopInventory().getSize() == 27, "duplicate use opens one Bedrock action menu");
            for (ItemStack item : view.getTopInventory().getContents()) {
                require(!text(item).contains("right-click"), "action menu has no right-click hints");
            }
            require(click(handler, 0, ClickType.LEFT).isCancelled()
                    && click(handler, 27, ClickType.SHIFT_LEFT).isCancelled(), "menu blocks filler and player-inventory transfers");
            permissions.remove("smartpack.use");
            click(handler, 11, ClickType.LEFT);
            click(handler, 11, ClickType.LEFT);
        });
        steps.add(() -> {
            require(messages.size() == 1 && messages.getFirst().contains("permission"), "inventory action checks permission once");
            permissions.add("smartpack.use");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> {
            require(view.getTopInventory().getItem(15).getType() == Material.GRAY_DYE
                    && text(view.getTopInventory().getItem(15)).contains("Enable Auto"), "disabled auto button uses dye and offers enable");
            click(handler, 15, ClickType.LEFT);
        });
        steps.add(() -> {
            require(plugin.isAutoPackEnabledForPlayer(playerId), "ordinary menu click enables auto mode");
            require(text(storage.getItem(0)).contains("Auto mode: Enabled"), "enabling auto immediately updates item status");
            javaHandler.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));
            require(text(storage.getItem(0)).contains("Right-click to pack")
                    && text(storage.getItem(0)).contains("Auto mode: Enabled"), "Java join preserves player's enabled status");
            handler.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));
            require(text(storage.getItem(0)).contains("Open SmartPacker actions to change auto mode."),
                    "Bedrock lore points to SmartPacker actions for auto mode");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> {
            require(view.getTopInventory().getItem(15).getType() == Material.LIME_DYE
                    && text(view.getTopInventory().getItem(15)).contains("Disable Auto"), "enabled auto button uses dye and offers disable");
            click(handler, 15, ClickType.LEFT);
            click(handler, 15, ClickType.LEFT);
        });
        steps.add(() -> {
            require(!plugin.isAutoPackEnabledForPlayer(playerId)
                    && text(storage.getItem(0)).contains("Auto mode: Disabled"), "Bedrock disables auto once and immediately refreshes lore");
            require(messages.stream().anyMatch(s -> s.contains("Auto-pack disabled")), "disabling auto sends disabled feedback");
            click(javaHandler, 9, ClickType.SHIFT_RIGHT);
        });
        steps.add(() -> {
            require(plugin.isAutoPackEnabledForPlayer(playerId)
                    && text(storage.getItem(0)).contains("Auto mode: Enabled"), "Java shift-right-click enables auto");
            click(javaHandler, 9, ClickType.SHIFT_RIGHT);
        });
        steps.add(() -> {
            require(!plugin.isAutoPackEnabledForPlayer(playerId)
                    && text(storage.getItem(0)).contains("Auto mode: Disabled"), "Java shift-right-click disables auto");
            handler.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));
            require(text(storage.getItem(0)).contains("Hold and use on a block")
                    && text(storage.getItem(0)).contains("Auto mode: Disabled"), "Bedrock join refreshes same item with player's disabled status");
            plugin.getConfig().set("activation.smart_packer_item.cooldown.enabled", true);
            plugin.getConfig().set("activation.smart_packer_item.cooldown.seconds", 10);
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> {
            require(view.getTopInventory().getItem(15).getType() == Material.GRAY_STAINED_GLASS_PANE,
                    "cooldown mode hides auto button");
            click(handler, 15, ClickType.LEFT);
        });
        steps.add(() -> {
            require(!plugin.isAutoPackEnabledForPlayer(playerId), "cooldown mode prevents menu auto activation");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 11, ClickType.LEFT));
        steps.add(() -> {
            require(text(storage.getItem(0)).contains("Cooldown: 10s"), "inventory action starts cooldown with Bedrock lore");
            require(!text(storage.getItem(0)).contains("right-click"), "cooldown refresh keeps Bedrock instructions");
            messages.clear();
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 11, ClickType.LEFT));
        steps.add(() -> {
            require(messages.stream().anyMatch(s -> s.contains("cooling down")), "repeated menu action honors cooldown");
            plugin.getConfig().set("chest_pack.smart_packer_item", false);
            messages.clear();
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            require(messages.stream().anyMatch(s -> s.contains("Chest packing is disabled")), "menu respects chest packing setting");
            plugin.getConfig().set("chest_pack.smart_packer_item", true);
            messages.clear();
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            require(messages.stream().anyMatch(s -> s.contains("Use the held SmartPacker on the chest")),
                    "chest action waits for a chest interaction");
            messages.clear();
            target.setType(Material.CHEST);
            Chest chest = (Chest) target.getState();
            seed(chest.getInventory(), 19);
            chestBefore = snapshot(chest.getInventory());
            PlayerInteractEvent attempt = interact(handler, EquipmentSlot.HAND, storage.getItem(0));
            require(attempt.useInteractedBlock() != Event.Result.DENY && attempt.useItemInHand() == Event.Result.DENY,
                    "armed interaction allows the normal chest open and prevents placement");
            // Simulate a protection plugin denying the block or cancelling its inventory open.
            attempt.setUseInteractedBlock(Event.Result.DENY);
        });
        steps.add(() -> {
            Chest chest = (Chest) target.getState();
            require(Arrays.equals(chestBefore, chest.getInventory().getContents())
                            && messages.stream().anyMatch(s -> s.contains("must be able to open")),
                    "blocked chest contents stay intact");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            messages.clear();
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents())
                            && messages.stream().anyMatch(s -> s.contains("must be able to open")),
                    "an uncancelled interaction that fails to open the chest cannot pack it");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            messages.clear();
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
            Block other = target.getRelative(BlockFace.EAST);
            other.setType(Material.TRAPPED_CHEST);
            Inventory wrong = ((Chest) other.getState()).getInventory();
            seed(wrong, 19);
            otherBefore = snapshot(wrong);
            view = createView(wrong);
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents())
                            && Arrays.equals(otherBefore, view.getTopInventory().getContents())
                            && messages.stream().anyMatch(s -> s.contains("must be able to open")),
                    "opening a different chest cannot authorize the clicked chest");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            messages.clear();
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
            view = createView(((Chest) target.getState()).getInventory());
        });
        steps.add(() -> {
            require(messages.stream().anyMatch(s -> s.contains("cooling down")),
                    "the newly opened matching chest reaches SmartPacker activation");
            messages.clear();
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> {
            storage.clear();
            click(handler, 15, ClickType.LEFT);
        });
        steps.add(() -> require(!plugin.isAutoPackEnabledForPlayer(playerId) && messages.isEmpty(),
                "removing SmartPacker before choosing action prevents activation"));
        addChestPackingChecks(javaHandler);
        addSchedulerChecks(javaHandler);
        next(0, finished);
    }

    private void addSchedulerChecks(final PackCommand javaHandler) throws ReflectiveOperationException {
        var config = plugin.getConfig();
        var ticksField = PackCommand.class.getDeclaredField("lastAutoPackTicks");
        ticksField.setAccessible(true);
        Map<?, ?> autoTicks = (Map<?, ?>) ticksField.get(javaHandler);
        var expiryField = PackCommand.class.getDeclaredField("smartPackerCooldownUntilTicks");
        expiryField.setAccessible(true);
        Map<?, ?> itemExpiry = (Map<?, ?>) expiryField.get(javaHandler);
        var refresh = PackCommand.class.getDeclaredMethod("refreshSmartPackerItems", Player.class);
        refresh.setAccessible(true);
        Runnable refreshItems = () -> {
            try {
                refresh.invoke(javaHandler, player);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        };
        Runnable pickup = () -> javaHandler.onEntityPickupItem(new EntityPickupItemEvent(player, null, 0));
        Runnable reconnect = () -> {
            javaHandler.onPlayerQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
            player = createPlayer();
            view = createView(Bukkit.createInventory(null, 9));
        };
        Supplier<Material> material = () -> storage.getItem(1).getType();

        steps.add(() -> {
            config.set("auto_pack.cooldown_ticks", 0);
            config.set("auto_pack.delay_ticks", 4);
            config.set("auto_pack.triggers.pickup", true);
            plugin.setAutoPackEnabledForPlayer(playerId, true);
            storage.setItem(1, new ItemStack(Material.COPPER_INGOT, 18));
            pickup.run();
        });
        steps.add(() -> {
            reconnect.run();
            pickup.run();
        });
        steps.add(() -> require(material.get() == Material.COPPER_INGOT && !autoTicks.containsKey(playerId),
                "old pickup callback cannot pack or consume the new session's queued pickup"));
        steps.add(() -> {
            require(material.get() == Material.COPPER_BLOCK && autoTicks.containsKey(playerId),
                    "the new session packs after its own pickup delay");
            reconnect.run();
            storage.setItem(1, new ItemStack(Material.COPPER_INGOT, 18));
            pickup.run();
            plugin.setAutoPackEnabledForPlayer(playerId, false);
        });
        steps.add(() -> {});
        steps.add(() -> {
            require(material.get() == Material.COPPER_INGOT && !autoTicks.containsKey(playerId),
                    "disabling the preference before execution prevents packing and cooldown");
            plugin.setAutoPackEnabledForPlayer(playerId, true);
            pickup.run();
            config.set("auto_pack.triggers.pickup", false);
        });
        steps.add(() -> {});
        steps.add(() -> {
            require(material.get() == Material.COPPER_INGOT && !autoTicks.containsKey(playerId),
                    "disabling the pickup trigger before execution prevents packing and cooldown");
            config.set("auto_pack.triggers.pickup", true);
            storage.setItem(1, null);
            storage.setItem(3, new ItemStack(Material.IRON_INGOT, 18));
            javaHandler.executePack(player);
            storage.setItem(1, new ItemStack(Material.COPPER_INGOT, 18));
            pickup.run();
        });
        steps.add(() -> {});
        steps.add(() -> {
            require(material.get() == Material.COPPER_BLOCK && !autoTicks.containsKey(playerId),
                    "an active inventory pack covers arriving items without starting an automatic cooldown");
            reconnect.run();
            plugin.setPackInputExcludedNextRun(playerId, Material.COPPER_INGOT, true);
            storage.setItem(3, new ItemStack(Material.IRON_INGOT, 18));
            javaHandler.executePack(player);
            storage.setItem(1, new ItemStack(Material.COPPER_INGOT, 18));
            pickup.run();
            pickup.run();
        });
        steps.add(() -> {});
        steps.add(() -> require(material.get() == Material.COPPER_INGOT && !autoTicks.containsKey(playerId),
                "a busy pack that skips the arriving material preserves the pickup without starting its cooldown"));
        for (int tick = 0; tick < 4; tick++) {
            steps.add(() -> {});
        }
        steps.add(() -> {
            require(material.get() == Material.COPPER_BLOCK && autoTicks.containsKey(playerId),
                    "one automatic follow-up packs material skipped by the active run");
            followUpTick = autoTicks.get(playerId);
        });
        for (int step = 0; step < 7; step++) {
            steps.add(() -> {});
        }
        steps.add(() -> {
            require(followUpTick.equals(autoTicks.get(playerId)), "duplicate pickups leave no extra follow-up or idle retry");
            reconnect.run();
            storage.setItem(3, new ItemStack(Material.IRON_INGOT, 18));
            javaHandler.executePack(player);
            storage.setItem(1, new ItemStack(Material.COPPER_INGOT, 18));
            reconnect.run();
        });
        steps.add(() -> {
            require(material.get() == Material.COPPER_INGOT && !autoTicks.containsKey(playerId),
                    "an old settling pass cannot mutate the reconnected player's inventory");
            config.set("activation.smart_packer_item.cooldown.seconds", 1);
            config.set("activation.smart_packer_item.cooldown.enabled", true);
            cursor = plugin.createSmartPackerItem();
            refreshItems.run();
            slotWrites = cursorWrites = refreshes = 0;
            refreshItems.run();
            require(slotWrites == 0 && cursorWrites == 0 && refreshes == 0,
                    "unchanged tooltips produce no inventory or cursor writes or full refresh");
            click(javaHandler, 9, ClickType.RIGHT);
        });
        steps.add(() -> {
            require(itemExpiry.containsKey(playerId) && text(storage.getItem(0)).contains("Cooldown: 1s")
                            && text(cursor).contains("Cooldown: 1s") && slotWrites == 1 && cursorWrites == 1 && refreshes == 1,
                    "a changed tooltip updates both stacks and refreshes the inventory once");
            reconnect.run();
            refreshItems.run();
            require(slotWrites == 1 && cursorWrites == 1 && refreshes == 1 && itemExpiry.containsKey(playerId),
                    "reconnect keeps the active cooldown and unchanged tooltip");
            messages.clear();
            click(javaHandler, 9, ClickType.RIGHT);
        });
        steps.add(() -> require(messages.stream().anyMatch(message -> message.contains("cooling down")),
                "the reconnected player cannot bypass the item cooldown"));
        for (int tick = 0; tick < 10; tick++) {
            steps.add(() -> {});
        }
        steps.add(() -> {
            refreshItems.run();
            require(text(storage.getItem(0)).contains("Cooldown: Ready") && text(cursor).contains("Cooldown: Ready"),
                    "item and cursor tooltips become ready after the original cooldown expires");
        });
        addNearbySchedulerChecks(javaHandler, autoTicks, pickup, reconnect);
    }

    private void addNearbySchedulerChecks(
            final PackCommand javaHandler, final Map<?, ?> autoTicks, final Runnable pickup, final Runnable reconnect
    ) throws ReflectiveOperationException {
        var config = plugin.getConfig();
        var pendingField = PackCommand.class.getDeclaredField("pendingAutoPack");
        pendingField.setAccessible(true);
        Map<?, ?> pending = (Map<?, ?>) pendingField.get(javaHandler);
        Block table = target.getWorld().getBlockAt(971, 104, 968);
        Location boundary = new Location(table.getWorld(), 968.9, 100.9, 968.9);
        Location outside = boundary.clone().subtract(1, 0, 0);
        Runnable enter = () -> {
            playerLocation = boundary;
            javaHandler.onPlayerMove(new PlayerMoveEvent(player, outside, boundary));
        };
        Runnable excludeIron = () -> plugin.setPackInputExcludedNextRun(playerId, Material.IRON_INGOT, true);
        Runnable checkStaleEntry = () -> {
            require(packed(storage, 0, 18) && !autoTicks.containsKey(playerId) && !pending.containsKey(playerId)
                            && plugin.getPackInputExcludedNextRunSnapshot(playerId).contains(Material.IRON_INGOT)
                            && messages.isEmpty(),
                    "stale table entry preserves inventory and next-run exclusion without starting cooldown or reporting success");
        };

        steps.add(() -> {
            reconnect.run();
            config.set("activation.mode", "COMMAND");
            config.set("requirements.crafting_table_mode", "NEARBY_ONLY");
            config.set("requirements.crafting_table_range", 5);
            config.set("requirements.bypass_crafting_table_for_small_recipes", true);
            config.set("requirements.small_recipe_bypass_max_ratio_in", 9);
            config.set("auto_pack.triggers.crafting_table_place", true);
            config.set("auto_pack.triggers.crafting_table_nearby", true);
            config.set("auto_pack.feedback.success_actionbar", true);
            config.set("auto_pack.delay_ticks", 2);
            storage.clear();
            messages.clear();
            seed(storage, 18);
            excludeIron.run();
            // A simulated player provides no chunk tickets. Keep the fixture chunk loaded across ticks.
            table.getChunk().addPluginChunkTicket(owner);
            table.setType(Material.CRAFTING_TABLE);
            enter.run();
            require(pending.containsKey(playerId), "entry queues while the table is at the exact sphere boundary");
            table.setType(Material.AIR);
        });
        steps.add(() -> {
            checkStaleEntry.run();
            table.setType(Material.CRAFTING_TABLE);
            enter.run();
            require(pending.containsKey(playerId), "entry queues before the player leaves the table radius");
            playerLocation = outside;
        });
        steps.add(() -> {
            checkStaleEntry.run();
            enter.run();
            require(pending.containsKey(playerId), "entry queues again after table replacement");
        });
        steps.add(() -> {
            require(autoTicks.containsKey(playerId), "boundary entry starts at the configured delay");
            require(packed(storage, 2, 0) && plugin.getPackInputExcludedNextRunSnapshot(playerId).isEmpty(),
                    "valid boundary entry packs and consumes its next-run exclusion");
            followUpTick = autoTicks.get(playerId);
            table.setType(Material.AIR);
            seed(storage, 18);
            excludeIron.run();
        });
        for (int step = 0; step < 7; step++) {
            steps.add(() -> {});
        }
        steps.add(() -> {
            require(packed(storage, 0, 18) && followUpTick.equals(autoTicks.get(playerId))
                            && plugin.getPackInputExcludedNextRunSnapshot(playerId).contains(Material.IRON_INGOT)
                            && messages.isEmpty(),
                    "losing the table during settling stops further packing and completion feedback");
            reconnect.run();
            javaHandler.executePack(player);
            require(packed(storage, 2, 0) && !autoTicks.containsKey(playerId),
                    "manual packing still uses the small-recipe bypass away from tables");
            reconnect.run();
            seed(storage, 18);
            table.setType(Material.CRAFTING_TABLE);
            enter.run();
            pickup.run();
            table.setType(Material.AIR);
        });
        steps.add(() -> {
            require(packed(storage, 2, 0) && autoTicks.containsKey(playerId),
                    "an enabled coalesced pickup still packs via the small-recipe bypass after table removal");
            reconnect.run();
            config.set("auto_pack.cooldown_ticks", 24);
            storage.clear();
            storage.setItem(3, new ItemStack(Material.IRON_INGOT, 18));
            plugin.setPackInputExcludedNextRun(playerId, Material.COPPER_INGOT, true);
            pickup.run();
        });
        steps.add(() -> {
            followUpTick = autoTicks.get(playerId);
            require(followUpTick != null, "pickup starts the run and cooldown before placement");
            table.setType(Material.CRAFTING_TABLE);
            javaHandler.onBlockPlace(new BlockPlaceEvent(table, table.getState(), table.getRelative(BlockFace.DOWN),
                    new ItemStack(Material.CRAFTING_TABLE), player, true, EquipmentSlot.HAND));
            require(pending.containsKey(playerId), "placement queues while the original pack is settling");
        });
        for (int step = 0; step < 7; step++) {
            steps.add(() -> {});
        }
        steps.add(() -> {
            require(pending.containsKey(playerId) && followUpTick.equals(autoTicks.get(playerId)),
                    "valid placement remains queued for its one cooldown wake-up after the busy run");
            table.setType(Material.AIR);
            seed(storage, 18);
            excludeIron.run();
            messages.clear();
        });
        for (int step = 0; step < 5; step++) {
            steps.add(() -> {});
        }
        steps.add(() -> {
            require(packed(storage, 0, 18) && followUpTick.equals(autoTicks.get(playerId))
                            && !pending.containsKey(playerId) && messages.isEmpty()
                            && plugin.getPackInputExcludedNextRunSnapshot(playerId).contains(Material.IRON_INGOT),
                    "placement cooldown wake-up drops the removed table reason without packing, cooldown or exclusion changes");
            table.getChunk().removePluginChunkTicket(owner);
        });
    }

    private void addChestPackingChecks(final PackCommand javaHandler) {
        steps.add(() -> {
            plugin.getConfig().set("activation.smart_packer_item.cooldown.enabled", false);
            plugin.getConfig().set("requirements.crafting_table_mode", "DISABLED");
            storage.setItem(0, plugin.createSmartPackerItem());
            storage.setItem(1, new ItemStack(Material.COPPER_INGOT, 19));
            storageBefore = snapshot(storage);
            seed(targetInventory(), 19);
            view = createView(targetInventory());
            click(javaHandler, 27, ClickType.RIGHT);
        });
        steps.add(() -> {
            require(packed(targetInventory(), 2, 1) && Arrays.equals(storageBefore, storage.getContents()),
                    "Java packs only the original open single chest");
            Inventory chest = targetInventory();
            seed(chest, 19);
            chestBefore = snapshot(chest);
            click(javaHandler, 27, ClickType.RIGHT);
            view = createView(Bukkit.createInventory(null, 9));
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents())
                            && Arrays.equals(storageBefore, storage.getContents()),
                    "closing a Java chest action preserves every chest and player stack");
            view = createView(targetInventory());
            click(javaHandler, 27, ClickType.RIGHT);
            view = createView(targetInventory());
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents()),
                    "reopening the same chest in a new view preserves every stack");
            click(javaHandler, 27, ClickType.RIGHT);
            Inventory other = ((Chest) target.getRelative(BlockFace.EAST).getState()).getInventory();
            view = createView(other);
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents())
                            && Arrays.equals(otherBefore, view.getTopInventory().getContents()),
                    "switching to another chest preserves every stack in both chests");
            view = createView(targetInventory());
            click(javaHandler, 27, ClickType.RIGHT);
            permissions.remove("smartpack.chest");
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents()), "revoked Java chest permission preserves every stack");
            permissions.add("smartpack.chest");
            click(javaHandler, 27, ClickType.RIGHT);
            permissions.remove("smartpack.use");
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents()), "revoked Java use permission preserves every stack");
            permissions.add("smartpack.use");
            click(javaHandler, 27, ClickType.RIGHT);
            connected = false;
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents()),
                    "a disconnected Java player instance cannot pack, even if its UUID is online");
            connected = true;
            click(javaHandler, 27, ClickType.RIGHT);
            plugin.getConfig().set("chest_pack.smart_packer_item", false);
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents())
                            && Arrays.equals(storageBefore, storage.getContents()),
                    "disabling item chest packing after the click preserves every stack");
            plugin.getConfig().set("chest_pack.smart_packer_item", true);
            click(javaHandler, 27, ClickType.RIGHT);
            target.setType(Material.AIR);
            target.setType(Material.CHEST);
            seed(targetInventory(), 19);
            otherBefore = snapshot(view.getTopInventory());
        });
        steps.add(() -> {
            require(Arrays.equals(chestBefore, targetInventory().getContents())
                            && Arrays.equals(otherBefore, view.getTopInventory().getContents()),
                    "replacing the chest at the same coordinates preserves the old and new stacks");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
            view = createView(targetInventory());
        });
        steps.add(() -> {
            require(packed(targetInventory(), 2, 1), "Bedrock fallback packs an allowed, confirmed single chest");
            Inventory combined = makeDoubleChest(target, target.getRelative(BlockFace.EAST), Material.TRAPPED_CHEST);
            seed(combined, 10);
            combined.setItem(27, new ItemStack(Material.COPPER_INGOT, 18));
            view = createView(combined);
            click(javaHandler, 54, ClickType.RIGHT);
        });
        steps.add(() -> {
            require(packed(targetInventory(), 3, 1), "Java packs both halves of the original open double trapped chest");
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            Inventory combined = targetInventory();
            seed(combined, 10);
            combined.setItem(27, new ItemStack(Material.COPPER_INGOT, 18));
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
            view = createView(combined);
        });
        steps.add(() -> {
            require(packed(targetInventory(), 3, 1), "Bedrock fallback packs both halves of the confirmed open double chest");
            storageBefore = snapshot(storage);
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
        });
        steps.add(() -> click(handler, 13, ClickType.LEFT));
        steps.add(() -> {
            Inventory combined = targetInventory();
            seed(combined, 19);
            chestBefore = snapshot(combined);
            interact(handler, EquipmentSlot.HAND, storage.getItem(0));
            view = createView(combined);
            permissions.remove("smartpack.chest");
        });
        steps.add(() -> require(Arrays.equals(chestBefore, targetInventory().getContents())
                        && Arrays.equals(storageBefore, storage.getContents()),
                "revoking Bedrock chest permission before confirmation preserves every stack"));
    }

    private Inventory targetInventory() {
        return ((Chest) target.getState()).getInventory();
    }

    private void next(final int index, final Consumer<Throwable> finished) {
        Bukkit.getScheduler().runTaskLater(owner, () -> {
            try {
                if (index == steps.size()) {
                    finished.accept(null);
                    return;
                }
                steps.get(index).run();
                next(index + 1, finished);
            } catch (Throwable failure) {
                finished.accept(failure);
            }
        }, 2L);
    }

    private void checkAutoControlVisibility() throws ReflectiveOperationException {
        var create = PackCommand.class.getDeclaredMethod("createSmartPackerForm", Player.class);
        create.setAccessible(true);
        boolean previous = plugin.isAutoPackEnabledForPlayer(playerId);
        plugin.setAutoPackEnabledForPlayer(playerId, true);
        try {
            Object enabledForm = create.invoke(handler, player);
            var buttons = enabledForm.getClass().getDeclaredMethod("buttons");
            var content = enabledForm.getClass().getDeclaredMethod("content");
            buttons.setAccessible(true);
            content.setAccessible(true);
            require(((List<?>) buttons.invoke(enabledForm)).size() == 4
                            && content.invoke(enabledForm).toString().contains("Auto mode: Enabled"),
                    "available auto mode adds a button and status to the native form");

            plugin.getConfig().set("auto_pack.enabled", false);
            Object disabledForm = create.invoke(handler, player);
            require(((List<?>) buttons.invoke(disabledForm)).size() == 3
                            && !content.invoke(disabledForm).toString().contains("Auto mode:"),
                    "server-disabled auto-pack hides the native button and status despite a saved enabled preference");
        } finally {
            plugin.getConfig().set("auto_pack.enabled", true);
            plugin.setAutoPackEnabledForPlayer(playerId, previous);
        }
    }

    private void checkLore() {
        ItemStack item = storage.getItem(0);
        plugin.updateSmartPackerItemLore(item, 0, true);
        require(text(item).contains("Hold and use on a block") && !text(item).contains("right-click"), "Bedrock item lore uses action menu");
        plugin.updateSmartPackerItemLore(item, 0, false);
        require(text(item).contains("Right-click to pack") && text(item).contains("shift-right-click"), "same item switches back to Java lore");
        for (boolean bedrock : new boolean[]{false, true}) {
            plugin.updateSmartPackerItemLore(item, 0, bedrock, true);
            require(text(item).contains("Auto mode: Enabled"), "enabled player status appears for " + (bedrock ? "Bedrock" : "Java"));
            plugin.updateSmartPackerItemLore(item, 0, bedrock, false);
            require(text(item).contains("Auto mode: Disabled"), "disabled player status appears for " + (bedrock ? "Bedrock" : "Java"));
        }
        plugin.getConfig().set("auto_pack.enabled", false);
        for (boolean bedrock : new boolean[]{false, true}) {
            plugin.updateSmartPackerItemLore(item, 0, bedrock, true);
            require(!text(item).contains("Auto mode"), "disabled auto-pack removes all auto lore for " + (bedrock ? "Bedrock" : "Java"));
        }
        plugin.getConfig().set("auto_pack.enabled", true);
        plugin.updateSmartPackerItemLore(item, 0, true);
        require(text(item).contains("Open SmartPacker actions to change auto mode.")
                        && text(item).contains("Auto mode packs after item pickups."),
                "re-enabling auto-pack restores instructions on the same item");
        plugin.getConfig().set("activation.smart_packer_item.cooldown.enabled", true);
        plugin.updateSmartPackerItemLore(item, 100, true);
        require(text(item).contains("Cooldown: 5s") && !text(item).contains("change auto mode"), "Bedrock cooldown replaces auto instructions");
        require(plugin.isSmartPackerItem(item), "client lore changes preserve item marker");
        plugin.getConfig().set("activation.smart_packer_item.cooldown.enabled", false);
    }

    private PlayerInteractEvent interact(final PackCommand targetHandler, final EquipmentSlot hand, final ItemStack item) {
        PlayerInteractEvent event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, item, target, BlockFace.UP, hand);
        targetHandler.onPlayerInteract(event);
        return event;
    }

    private InventoryClickEvent click(final PackCommand targetHandler, final int slot, final ClickType type) {
        InventoryClickEvent event = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, slot, type, InventoryAction.PICKUP_ALL);
        targetHandler.onInventoryClick(event);
        return event;
    }

    private InventoryView createView(final Inventory top) {
        return (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(), new Class<?>[]{InventoryView.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getTopInventory" -> top;
                    case "getBottomInventory" -> inventory;
                    case "getPlayer" -> player;
                    case "getType" -> InventoryType.CHEST;
                    case "getInventory" -> (int) args[0] < 0 ? null : (int) args[0] < top.getSize() ? top : inventory;
                    case "convertSlot" -> (int) args[0] < top.getSize() ? args[0] : (int) args[0] - top.getSize();
                    case "getItem" -> (int) args[0] < top.getSize() ? top.getItem((int) args[0]) : storage.getItem((int) args[0] - top.getSize());
                    default -> throw new UnsupportedOperationException("Unexpected view call: " + method);
                });
    }

    private String text(final ItemStack item) {
        var meta = item.getItemMeta();
        String text = meta.hasDisplayName() ? PlainTextComponentSerializer.plainText().serialize(meta.displayName()) : "";
        if (meta.hasLore()) {
            for (Component line : meta.lore()) {
                text += "\n" + PlainTextComponentSerializer.plainText().serialize(line);
            }
        }
        return text;
    }

    private void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        owner.getLogger().info("PASS: " + message);
    }
}

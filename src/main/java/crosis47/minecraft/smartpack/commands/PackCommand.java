package crosis47.minecraft.smartpack.commands;

import crosis47.minecraft.smartpack.PackRule;
import crosis47.minecraft.smartpack.SmartPack;
import crosis47.minecraft.smartpack.compatibility.BedrockForms;
import crosis47.minecraft.smartpack.compatibility.BedrockPlayerDetector;
import crosis47.minecraft.smartpack.compatibility.PaperChestOpener;
import crosis47.minecraft.smartpack.requirements.CraftingTableMode;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.ShulkerBox;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.RayTraceResult;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Level;

public final class PackCommand implements Listener {

    private static final int EXCLUDE_MENU_SIZE = 54;
    private static final int EXCLUDE_MENU_CONTENT_SIZE = 45;
    private static final int EXCLUDE_MENU_PREVIOUS_SLOT = 45;
    private static final int EXCLUDE_MENU_MODE_SLOT = 47;
    private static final int EXCLUDE_MENU_INFO_SLOT = 49;
    private static final int EXCLUDE_MENU_NEXT_SLOT = 50;
    private static final int EXCLUDE_MENU_APPLY_SLOT = 52;
    private static final int EXCLUDE_MENU_CANCEL_SLOT = 53;
    private static final int SMART_PACKER_INVENTORY_SLOT = 11;
    private static final int SMART_PACKER_CHEST_SLOT = 13;
    private static final int SMART_PACKER_AUTO_SLOT = 15;
    private static final int SMART_PACKER_CLOSE_SLOT = 22;
    private static final int BEDROCK_CHEST_SELECTION_TICKS = 300;
    private static final long PACK_PASS_DELAY_TICKS = 1L;
    private static final int PACK_SETTLE_TICKS = 10;
    // An inclusive sphere at radius 8 contains at most 2,109 block positions.
    private static final int MAX_CRAFTING_TABLE_RANGE = 8;
    private static final double MAX_PICKUP_ESTIMATE_RADIUS = 16.0D;
    private static final int MAX_PICKUP_ESTIMATE_ENTITIES = 256;

    private final SmartPack plugin;
    private final Predicate<UUID> isBedrockPlayer;
    private final BedrockForms bedrockForms;
    private final Map<UUID, Object> openSmartPackerForms = new HashMap<>();
    private final Map<UUID, Integer> pendingBedrockChestPacks = new HashMap<>();
    private final Map<UUID, ExcludeMenuHolder> excludeMenuSessions = new HashMap<>();
    private final Map<UUID, RunningPack> packInProgress = new HashMap<>();
    private final Map<UUID, PendingAutoPack> pendingAutoPack = new HashMap<>();
    private final Map<UUID, Long> lastAutoPackTicks = new HashMap<>();
    private final Map<UUID, Long> lastAutoInventoryFullMessageTicks = new HashMap<>();
    private final Map<UUID, Long> smartPackerCooldownUntilTicks = new HashMap<>();
    private PaperChestOpener paperChestOpener;
    private boolean chestOpenUnavailable;

    public PackCommand(final SmartPack plugin) {
        this(plugin, new BedrockPlayerDetector(plugin)::isBedrockPlayer);
    }

    PackCommand(final SmartPack plugin, final Predicate<UUID> isBedrockPlayer) {
        this.plugin = plugin;
        this.isBedrockPlayer = isBedrockPlayer;
        this.bedrockForms = new BedrockForms(plugin);
        Bukkit.getScheduler().runTaskTimer(
                plugin,
                this::refreshSmartPackerCooldownTooltips,
                20L,
                20L
        );
    }

    public LiteralCommandNode<CommandSourceStack> createCommand() {
        return Commands.literal("pack")
                .requires(source -> source.getSender().hasPermission("smartpack.use"))
                .executes(context -> runCommand(context.getSource().getSender()))
                .then(Commands.literal("exclude")
                        .executes(context -> runCommand(context.getSource().getSender(), "exclude")))
                .then(Commands.literal("chest")
                        .requires(source -> !plugin.isSmartPackerItemModeEnabled() && isChestPackCommandEnabled()
                                && source.getSender().hasPermission("smartpack.chest"))
                        .executes(context -> runCommand(context.getSource().getSender(), "chest")))
                .then(Commands.literal("auto")
                        .requires(source -> !plugin.isSmartPackerItemModeEnabled() && isAutoPackAvailableInCurrentMode()
                                && hasAutoPackPermission(source.getSender()))
                        .executes(context -> runCommand(context.getSource().getSender(), "auto")))
                .then(Commands.literal("reload")
                        .requires(source -> source.getSender().hasPermission("smartpack.reload"))
                        .executes(context -> runCommand(context.getSource().getSender(), "reload")))
                .build();
    }

    private int runCommand(final CommandSender sender, final String... args) {
        return executeCommand(sender, args) ? Command.SINGLE_SUCCESS : 0;
    }

    private boolean executeCommand(final CommandSender sender, final String[] args) {
        if (args.length > 0) {
            if (args[0].equalsIgnoreCase("reload")) {
                if (!sender.hasPermission("smartpack.reload")) {
                    sender.sendMessage(getMessage(
                            "message.error.no_permission",
                            "You do not have permission to use this command."
                    ));
                    return true;
                }

                if (!plugin.tryReloadPluginConfig()) {
                    sender.sendMessage("SmartPack reload failed. The previous settings are still active. "
                            + "Check the server log for details about config.yml.");
                    return false;
                }
                sender.sendMessage(getMessage(
                        "message.reload",
                        "SmartPack config reloaded."
                ));
                return true;
            }

            if (args[0].equalsIgnoreCase("exclude")) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("This command can only be used by a player.");
                    return true;
                }

                openExcludeMenu(player, 0);
                return true;
            }

            if (args[0].equalsIgnoreCase("auto")) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("This command can only be used by a player.");
                    return true;
                }

                if (!player.hasPermission("smartpack.auto")) {
                    player.sendMessage(getMessage(
                            "message.error.no_permission",
                            "You do not have permission to use this command."
                    ));
                    return true;
                }

                if (!isAutoPackAvailableInCurrentMode()) {
                    sendAutoPackUnavailableForCommand(player);
                    return true;
                }

                if (plugin.isSmartPackerItemModeEnabled()) {
                    player.sendMessage(getMessage(
                            "message.info.auto_pack_smart_packer_item_required",
                            "Auto mode must be enabled through the Smart Packer item."
                    ));
                    return true;
                }

                boolean enabled = plugin.toggleAutoPackEnabledForPlayer(player.getUniqueId());
                sendAutoPackToggleMessage(player, enabled);
                return true;
            }

            if (args[0].equalsIgnoreCase("chest")) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("This command can only be used by a player.");
                    return true;
                }

                handleChestPackCommand(player);
                return true;
            }
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage("This command can only be used by a player.");
            return true;
        }

        if (plugin.isSmartPackerItemModeEnabled()) {
            if (!plugin.isSmartPackerCommandAllowed()) {
                player.sendMessage(getMessage(
                        isBedrockPlayer.test(player.getUniqueId())
                                ? "message.info.use_smart_packer_item_bedrock" : "message.info.use_smart_packer_item",
                        isBedrockPlayer.test(player.getUniqueId())
                                ? "Hold a SmartPacker and use it on a block to open its actions."
                                : "Use a Smart Packer from your inventory to pack materials."
                ));
                return true;
            }

            if (!plugin.hasSmartPackerItem(player.getInventory().getStorageContents())) {
                player.sendMessage(getMessage(
                        "message.error.smart_packer_item_required",
                        "You must have a Smart Packer in your inventory to use this command."
                ));
                return true;
            }

            if (!tryStartSmartPackerCooldown(player, true)) {
                return true;
            }
        }

        executePack(player, PackRequest.command());
        return true;
    }

    private void handleChestPackCommand(final Player player) {
        if (plugin.isSmartPackerItemModeEnabled()) {
            player.sendMessage(getMessage(
                    isBedrockPlayer.test(player.getUniqueId())
                            ? "message.info.chest_pack_command_mode_required_bedrock" : "message.info.chest_pack_command_mode_required",
                    isBedrockPlayer.test(player.getUniqueId())
                            ? "Select Pack Chest in the SmartPacker menu, then use the item on the chest."
                            : "Use the Smart Packer item while a chest is open to pack chest inventories."
            ));
            return;
        }

        if (!isChestPackCommandEnabled()) {
            sendChestPackDisabledMessage(player);
            return;
        }

        if (!hasSmartPackerPackPermission(player, true)) {
            return;
        }

        RayTraceResult hit = traceLookedAtBlock(player);
        Block target = hit == null ? null : hit.getHitBlock();
        if (!isChestBlock(target)) {
            player.sendMessage(getMessage(
                    "message.error.no_chest_target",
                    "Look at a chest within interaction range to pack it."
            ));
            return;
        }

        if (player.getGameMode() == GameMode.SPECTATOR) {
            sendChestOpenFailedMessage(player);
            return;
        }
        // Give block-interaction protections the actual target before asking Minecraft to open it.
        PlayerInteractEvent interaction = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK,
                player.getInventory().getItemInMainHand(), target, hit.getHitBlockFace(), EquipmentSlot.HAND,
                hit.getHitPosition().subtract(target.getLocation().toVector()));
        interaction.setUseItemInHand(Event.Result.DENY);
        interaction.callEvent();
        if (interaction.useInteractedBlock() == Event.Result.DENY || !player.isOnline()
                || player.getGameMode() == GameMode.SPECTATOR || !target.equals(getLookedAtBlock(player))
                || !isChestBlock(target)) {
            sendChestOpenFailedMessage(player);
            return;
        }
        if (!hasSmartPackerPackPermission(player, true)) {
            return;
        }
        if (plugin.isSmartPackerItemModeEnabled() || !isChestPackCommandEnabled()) {
            sendChestPackDisabledMessage(player);
            return;
        }

        InventoryView previous = player.getOpenInventory();
        if (!openCommandChest(player, target) || player.getOpenInventory() == previous) {
            sendChestOpenFailedMessage(player);
            return;
        }
        executePack(player, PackRequest.openedChest(player.getOpenInventory(), target, true));
    }

    private boolean openCommandChest(final Player player, final Block target) {
        if (chestOpenUnavailable) {
            return false;
        }
        try {
            if (paperChestOpener == null) {
                paperChestOpener = new PaperChestOpener();
            }
            return paperChestOpener.open(player, target);
        } catch (ReflectiveOperationException | LinkageError failure) {
            chestOpenUnavailable = paperChestOpener == null;
            plugin.getLogger().log(Level.WARNING, "Could not use Paper's native chest opener.", failure);
            return false;
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryClick(final InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof SmartPackerMenuHolder holder) {
            handleSmartPackerMenuClick(event, holder);
            return;
        }
        if (event.getView().getTopInventory().getHolder() instanceof ExcludeMenuHolder holder) {
            handleExcludeMenuClick(event, holder);
            return;
        }

        if (!plugin.isSmartPackerItemModeEnabled()) {
            return;
        }

        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        // Bedrock inventory clicks must remain available for moving the item.
        if (isBedrockPlayer.test(player.getUniqueId())) {
            return;
        }

        if (!(event.getClickedInventory() instanceof PlayerInventory)) {
            return;
        }

        if (!event.getClick().isRightClick()) {
            return;
        }

        if (!plugin.isSmartPackerItem(event.getCurrentItem())) {
            return;
        }

        event.setCancelled(true);

        boolean toggleAutoPack = event.getClick().isShiftClick();
        InventoryView clickedView = event.getView();
        PackRequest request = !toggleAutoPack && isChestPackSmartPackerItemEnabled()
                && isChestInventory(clickedView.getTopInventory())
                ? PackRequest.openedChest(clickedView, null, false) : PackRequest.manual();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            useSmartPacker(player, toggleAutoPack, request);
        });
    }

    @EventHandler
    public void onPlayerInteract(final PlayerInteractEvent event) {
        if (!plugin.isSmartPackerItemModeEnabled()
                || event.getHand() != EquipmentSlot.HAND
                || (event.getAction() != Action.RIGHT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_AIR)
                || !plugin.isSmartPackerItem(event.getItem())
                || !isBedrockPlayer.test(event.getPlayer().getUniqueId())) {
            return;
        }
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        Block clicked = event.getClickedBlock();
        Integer selectedAt = pendingBedrockChestPacks.get(playerId);
        boolean chestSelected = selectedAt != null && Bukkit.getCurrentTick() - selectedAt < BEDROCK_CHEST_SELECTION_TICKS;
        if (chestSelected && clicked == null) {
            // The client can also send a use-in-air packet for the same click.
            event.setCancelled(true);
            return;
        }
        if (chestSelected && isChestBlock(clicked)) {
            // Let Minecraft open the chest, including its lock, obstruction and plugin checks.
            // Prevent the SmartPacker itself from being placed, even if the open fails.
            event.setUseItemInHand(Event.Result.DENY);
            InventoryView previousView = player.getOpenInventory();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (pendingBedrockChestPacks.remove(playerId, selectedAt) && canUseBedrockSmartPacker(player)) {
                    packOpenedBedrockChest(player, event, clicked, previousView);
                }
            });
            return;
        }

        pendingBedrockChestPacks.remove(playerId);
        // Air interactions can be pre-cancelled by vanilla. Prevent item placement
        // and block activation while opening the action menu.
        event.setCancelled(true);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (canUseBedrockSmartPacker(player)
                    && !openSmartPackerForms.containsKey(player.getUniqueId())
                    && !(player.getOpenInventory().getTopInventory().getHolder() instanceof SmartPackerMenuHolder)) {
                if (!openSmartPackerForm(player)) {
                    openSmartPackerMenu(player);
                }
            }
        });
    }

    private void packOpenedBedrockChest(
            final Player player, final PlayerInteractEvent event, final Block clicked, final InventoryView previousView
    ) {
        if (!isChestPackSmartPackerItemEnabled()) {
            sendChestPackDisabledMessage(player);
            return;
        }
        InventoryView currentView = player.getOpenInventory();
        if (event.useInteractedBlock() == Event.Result.DENY || currentView == previousView
                || !isOpenedChestAt(currentView.getTopInventory(), clicked)) {
            player.sendMessage(getMessage("message.error.bedrock_chest_open_failed", "You must be able to open the chest to pack it."));
            return;
        }
        useSmartPacker(player, false, PackRequest.openedChest(currentView, clicked, false));
    }

    private boolean isOpenedChestAt(final Inventory inventory, final Block block) {
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof DoubleChest doubleChest) {
            return isChestHalfAt(doubleChest.getLeftSide(), block) || isChestHalfAt(doubleChest.getRightSide(), block);
        }
        return isChestHalfAt(holder, block);
    }

    private boolean isChestHalfAt(final InventoryHolder holder, final Block block) {
        return holder instanceof Chest chest && chest.isPlaced() && chest.getBlock().equals(block);
    }

    private boolean canUseBedrockSmartPacker(final Player player) {
        return player.isOnline() && plugin.isSmartPackerItemModeEnabled()
                && isBedrockPlayer.test(player.getUniqueId())
                && plugin.hasSmartPackerItem(player.getInventory().getStorageContents());
    }

    private SmartPackerForm createSmartPackerForm(final Player player) {
        UUID playerId = player.getUniqueId();
        boolean showAuto = isAutoPackAvailableInCurrentMode() && hasAutoPackPermission(player);
        boolean autoEnabled = showAuto && plugin.isAutoPackEnabledForPlayer(playerId);
        String content = "Choose what to pack.";
        Map<Integer, BedrockForms.Button> buttons = new LinkedHashMap<>();
        buttons.put(SMART_PACKER_INVENTORY_SLOT, new BedrockForms.Button("Pack Inventory", "textures/items/bundle"));
        buttons.put(SMART_PACKER_CHEST_SLOT, new BedrockForms.Button("Pack Chest", "textures/blocks/chest_front"));
        if (showAuto) {
            content = "Auto mode: " + (autoEnabled ? "Enabled" : "Disabled") + "\n" + content;
            buttons.put(SMART_PACKER_AUTO_SLOT, autoEnabled
                    ? new BedrockForms.Button("Disable Auto", "textures/items/dye_powder_red")
                    : new BedrockForms.Button("Enable Auto", "textures/items/dye_powder_lime"));
        }
        buttons.put(SMART_PACKER_CLOSE_SLOT, new BedrockForms.Button("Close", "textures/ui/cancel"));
        return new SmartPackerForm(content, List.copyOf(buttons.keySet()), List.copyOf(buttons.values()), autoEnabled);
    }

    private boolean openSmartPackerForm(final Player player) {
        UUID playerId = player.getUniqueId();
        SmartPackerForm form = createSmartPackerForm(player);
        // Form callbacks can arrive off the server thread. Only the current form can act.
        Object session = new Object();
        openSmartPackerForms.put(playerId, session);
        boolean sent = bedrockForms.sendSimpleForm(playerId, "SmartPacker", form.content(), form.buttons(),
                selection -> {
                    if (!plugin.isEnabled()) {
                        return;
                    }
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (!openSmartPackerForms.remove(playerId, session) || !canUseBedrockSmartPacker(player)
                                || selection < 0 || selection >= form.actions().size()) {
                            return;
                        }
                        int action = form.actions().get(selection);
                        if (action == SMART_PACKER_AUTO_SLOT) {
                            setSmartPackerAutoMode(player, !form.autoEnabled());
                            return;
                        }
                        runSmartPackerAction(player, action);
                    });
                }, () -> {
                    if (plugin.isEnabled()) {
                        Bukkit.getScheduler().runTask(plugin, () -> openSmartPackerForms.remove(playerId, session));
                    }
                });
        if (!sent) {
            openSmartPackerForms.remove(playerId, session);
        }
        return sent;
    }

    private void openSmartPackerMenu(final Player player) {
        SmartPackerMenuHolder holder = new SmartPackerMenuHolder(player.getUniqueId());
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("SmartPacker", NamedTextColor.DARK_GREEN));
        holder.inventory = inventory;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, createMenuFillerItem());
        }
        inventory.setItem(SMART_PACKER_INVENTORY_SLOT,
                createMenuControlItem(Material.CRAFTING_TABLE, "Pack Inventory", NamedTextColor.GREEN));
        inventory.setItem(SMART_PACKER_CHEST_SLOT, createMenuControlItem(Material.CHEST,
                "Pack Chest", NamedTextColor.GREEN, List.of(
                        Component.text("Then use the SmartPacker on the chest.", NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false))));
        if (isAutoPackAvailableInCurrentMode()) {
            boolean autoEnabled = plugin.isAutoPackEnabledForPlayer(player.getUniqueId());
            inventory.setItem(SMART_PACKER_AUTO_SLOT, createMenuControlItem(
                    autoEnabled ? Material.LIME_DYE : Material.GRAY_DYE,
                    autoEnabled ? "Disable Auto" : "Enable Auto",
                    autoEnabled ? NamedTextColor.RED : NamedTextColor.GREEN,
                    List.of(
                            Component.text("Auto mode: " + (autoEnabled ? "Enabled" : "Disabled"),
                                            autoEnabled ? NamedTextColor.GREEN : NamedTextColor.RED)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("Click to " + (autoEnabled ? "disable" : "enable") + " auto-pack.", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)
                    )));
        }
        inventory.setItem(SMART_PACKER_CLOSE_SLOT,
                createMenuControlItem(Material.BARRIER, "Close", NamedTextColor.RED));
        player.openInventory(inventory);
    }

    private void handleSmartPackerMenuClick(final InventoryClickEvent event, final SmartPackerMenuHolder holder) {
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || !holder.playerId.equals(player.getUniqueId())
                || holder.actionPending
                || !event.getClick().isLeftClick() && !event.getClick().isRightClick()) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot != SMART_PACKER_INVENTORY_SLOT && slot != SMART_PACKER_CHEST_SLOT
                && slot != SMART_PACKER_AUTO_SLOT && slot != SMART_PACKER_CLOSE_SLOT) {
            return;
        }
        if (slot == SMART_PACKER_AUTO_SLOT && !isAutoPackAvailableInCurrentMode()) {
            return;
        }
        holder.actionPending = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory() != holder.inventory) {
                return;
            }
            player.closeInventory();
            runSmartPackerAction(player, slot);
        });
    }

    private void runSmartPackerAction(final Player player, final int slot) {
        if (slot == SMART_PACKER_CLOSE_SLOT || !canUseBedrockSmartPacker(player)) {
            return;
        }
        if (slot == SMART_PACKER_CHEST_SLOT) {
            if (!isChestPackSmartPackerItemEnabled()) {
                sendChestPackDisabledMessage(player);
                return;
            }
            if (!hasSmartPackerPackPermission(player, true)) {
                return;
            }
            pendingBedrockChestPacks.put(player.getUniqueId(), Bukkit.getCurrentTick());
            player.sendMessage(getMessage("message.info.bedrock_chest_selected",
                    "Use the held SmartPacker on the chest within 15 seconds."));
            return;
        }
        useSmartPacker(player, slot == SMART_PACKER_AUTO_SLOT, PackRequest.manual());
    }

    private void useSmartPacker(final Player player, final boolean toggleAutoPack, final PackRequest request) {
        if (toggleAutoPack) {
            toggleAutoPackFromSmartPackerItem(player);
            return;
        }
        boolean authorized = request.chestTarget()
                ? isAuthorizedChestRequest(player, request) : hasSmartPackerPackPermission(player, false);
        if (authorized && tryStartSmartPackerCooldown(player, true)) {
            executePack(player, request);
        }
    }

    private boolean hasSmartPackerPackPermission(final Player player, final boolean chest) {
        if (!player.hasPermission("smartpack.use") || (chest && !player.hasPermission("smartpack.chest"))) {
            player.sendMessage(getMessage(
                    "message.error.no_permission",
                    "You do not have permission to use this command."
            ));
            return false;
        }
        return true;
    }

    private boolean isChestPackEnabled() {
        return plugin.getConfig().getBoolean("chest_pack.enabled", true);
    }

    private boolean isChestPackCommandEnabled() {
        return isChestPackEnabled() && plugin.getConfig().getBoolean("chest_pack.command", true);
    }

    private boolean isChestPackSmartPackerItemEnabled() {
        return isChestPackEnabled() && plugin.getConfig().getBoolean("chest_pack.smart_packer_item", true);
    }

    private void sendChestPackDisabledMessage(final Player player) {
        player.sendMessage(getMessage(
                "message.error.chest_pack_disabled",
                "Chest packing is disabled on this server."
        ));
    }

    private void sendChestOpenFailedMessage(final Player player) {
        player.sendMessage(getMessage("message.error.chest_open_failed", "You must be able to open the chest to pack it."));
    }

    private RayTraceResult traceLookedAtBlock(final Player player) {
        return player.rayTraceBlocks(getBlockInteractionRange(player), FluidCollisionMode.NEVER);
    }

    private Block getLookedAtBlock(final Player player) {
        RayTraceResult result = traceLookedAtBlock(player);
        return result == null ? null : result.getHitBlock();
    }

    private double getBlockInteractionRange(final Player player) {
        AttributeInstance range = player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE);
        if (range == null) {
            return 4.5D;
        }

        return Math.max(0.1D, range.getValue());
    }

    private boolean isChestInventory(final Inventory inventory) {
        InventoryHolder holder = inventory.getHolder();
        return holder instanceof Chest || holder instanceof DoubleChest;
    }

    private boolean isAuthorizedChestRequest(final Player player, final PackRequest request) {
        if (!hasSmartPackerPackPermission(player, true)) {
            return false;
        }
        if (request.fromCommand() ? plugin.isSmartPackerItemModeEnabled() || !isChestPackCommandEnabled()
                : !plugin.isSmartPackerItemModeEnabled() || !isChestPackSmartPackerItemEnabled()) {
            sendChestPackDisabledMessage(player);
            return false;
        }
        if (!request.fromCommand() && !plugin.hasSmartPackerItem(player.getInventory().getStorageContents())) {
            player.sendMessage(getMessage("message.error.smart_packer_item_required",
                    "You must have a Smart Packer in your inventory to use this command."));
            return false;
        }
        InventoryView view = request.chestView();
        Inventory inventory = view.getTopInventory();
        Block target = request.chestBlock();
        if (!player.isOnline() || !player.isConnected() || player.getGameMode() == GameMode.SPECTATOR
                || view.getPlayer() != player || player.getOpenInventory() != view
                || (target != null && !isOpenedChestAt(inventory, target))
                || (request.fromCommand() && !target.equals(getLookedAtBlock(player)))
                || !isLiveChestInventory(player, inventory)) {
            sendChestOpenFailedMessage(player);
            return false;
        }
        return true;
    }

    private boolean isLiveChestInventory(final Player player, final Inventory inventory) {
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof Chest chest && chest.isPlaced() && chest.getWorld().equals(player.getWorld())) {
            return chest.getBlock().getState(false) instanceof Chest current
                    && inventory.equals(current.getInventory());
        }
        if (inventory instanceof DoubleChestInventory doubleInventory && holder instanceof DoubleChest doubleChest
                && doubleChest.getLeftSide() instanceof Chest left && left.isPlaced()
                && left.getWorld().equals(player.getWorld())
                && left.getBlock().getState(false) instanceof Chest current
                && current.getInventory() instanceof DoubleChestInventory currentDouble) {
            // Compare both backing block entities. The combined inventory wrapper is recreated on lookup.
            return doubleInventory.getLeftSide().equals(currentDouble.getLeftSide())
                    && doubleInventory.getRightSide().equals(currentDouble.getRightSide());
        }
        return false;
    }

    private boolean isChestBlock(final Block block) {
        return block != null && (block.getType() == Material.CHEST || block.getType() == Material.TRAPPED_CHEST);
    }

    private boolean tryStartSmartPackerCooldown(final Player player, final boolean notifyWhenCoolingDown) {
        if (!plugin.isSmartPackerCooldownModeEnabled()
                || player.hasPermission("smartpack.cooldown.bypass")) {
            refreshSmartPackerItems(player);
            return true;
        }

        long cooldownTicks = plugin.getSmartPackerCooldownTicks();
        if (cooldownTicks <= 0L) {
            refreshSmartPackerItems(player);
            return true;
        }

        UUID playerId = player.getUniqueId();
        long remainingTicks = getRemainingSmartPackerCooldownTicks(playerId);
        if (remainingTicks > 0L) {
            if (notifyWhenCoolingDown) {
                String message = getMessage(
                        "message.info.smart_packer_cooldown_active",
                        "Smart Packer cooling down: [time]."
                ).replace("[time]", formatCooldownTicks(remainingTicks));
                sendActionBar(player, message);
            }
            refreshSmartPackerItems(player);
            return false;
        }

        smartPackerCooldownUntilTicks.put(playerId, Bukkit.getCurrentTick() + cooldownTicks);
        refreshSmartPackerItems(player);
        return true;
    }

    private long getRemainingSmartPackerCooldownTicks(final UUID playerId) {
        Long cooldownUntilTick = smartPackerCooldownUntilTicks.get(playerId);
        if (cooldownUntilTick == null) {
            return 0L;
        }

        long remainingTicks = cooldownUntilTick - Bukkit.getCurrentTick();
        return Math.max(0L, remainingTicks);
    }

    private void refreshSmartPackerCooldownTooltips() {
        if (!plugin.isSmartPackerItemModeEnabled()) {
            smartPackerCooldownUntilTicks.clear();
            return;
        }

        if (!plugin.isSmartPackerCooldownModeEnabled()) {
            smartPackerCooldownUntilTicks.clear();
        } else {
            long currentTick = Bukkit.getCurrentTick();
            List<UUID> readyPlayerIds = new ArrayList<>();
            smartPackerCooldownUntilTicks.entrySet().removeIf(entry -> {
                if (entry.getValue() > currentTick) {
                    return false;
                }

                readyPlayerIds.add(entry.getKey());
                return true;
            });

            for (UUID playerId : readyPlayerIds) {
                Player player = Bukkit.getPlayer(playerId);
                if (player != null && player.isOnline() && !player.hasPermission("smartpack.cooldown.bypass")) {
                    sendSmartPackerCooldownReadyMessage(player);
                }
            }
        }

        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshSmartPackerItems(player);
        }
    }

    private void refreshSmartPackerItems(final Player player) {
        if (player == null || !plugin.isSmartPackerItemModeEnabled()) {
            return;
        }

        long remainingTicks = player.hasPermission("smartpack.cooldown.bypass")
                ? 0L
                : getRemainingSmartPackerCooldownTicks(player.getUniqueId());
        boolean updated = false;
        boolean bedrock = isBedrockPlayer.test(player.getUniqueId());
        boolean autoPackEnabled = plugin.isAutoPackEnabledForPlayer(player.getUniqueId());

        PlayerInventory inventory = player.getInventory();
        ItemStack[] contents = inventory.getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (!plugin.isSmartPackerItem(item)) {
                continue;
            }

            if (plugin.updateSmartPackerItemLore(item, remainingTicks, bedrock, autoPackEnabled)) {
                inventory.setItem(slot, item);
                updated = true;
            }
        }

        ItemStack cursorItem = player.getItemOnCursor();
        if (plugin.isSmartPackerItem(cursorItem)
                && plugin.updateSmartPackerItemLore(cursorItem, remainingTicks, bedrock, autoPackEnabled)) {
            player.setItemOnCursor(cursorItem);
            updated = true;
        }

        if (updated) {
            player.updateInventory();
        }
    }

    private String formatCooldownTicks(final long ticks) {
        long seconds = Math.max(0L, (ticks + 19L) / 20L);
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

    @EventHandler(ignoreCancelled = true)
    public void onEntityPickupItem(final EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }

        queueAutoPack(player, AutoPackTrigger.PICKUP);
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryDrag(final InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof ExcludeMenuHolder) && !(holder instanceof SmartPackerMenuHolder)) {
            return;
        }

        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot < event.getView().getTopInventory().getSize()) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler
    public void onInventoryClose(final InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof ExcludeMenuHolder holder)) {
            return;
        }

        if (event.getPlayer() instanceof Player player) {
            finishExcludeMenu(player, holder, true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(final BlockPlaceEvent event) {
        if (!plugin.isSmartPackerItem(event.getItemInHand())) {
            if (event.getBlockPlaced().getType() == Material.CRAFTING_TABLE
                    && shouldCheckNearbyCraftingTableAutoTrigger(
                            event.getPlayer(),
                            AutoPackTrigger.CRAFTING_TABLE_PLACE
                    )) {
                queueAutoPack(event.getPlayer(), AutoPackTrigger.CRAFTING_TABLE_PLACE);
            }
            return;
        }

        event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerMove(final PlayerMoveEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (!hasChangedBlock(from, to)) {
            return;
        }

        Player player = event.getPlayer();
        if (!shouldCheckNearbyCraftingTableAutoTrigger(player, AutoPackTrigger.CRAFTING_TABLE_NEARBY)) {
            return;
        }

        int range = getCraftingTableRange();
        if (isNearCraftingTable(from, range) || !isNearCraftingTable(to, range)) {
            return;
        }

        queueAutoPack(player, AutoPackTrigger.CRAFTING_TABLE_NEARBY);
    }

    @EventHandler
    public void onPlayerJoin(final PlayerJoinEvent event) {
        plugin.cleanupSmartPackerItems(event.getPlayer());
        refreshSmartPackerItems(event.getPlayer());
        queueAutoPack(event.getPlayer(), AutoPackTrigger.JOIN);
    }

    @EventHandler
    public void onPlayerQuit(final PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        ExcludeMenuHolder holder = excludeMenuSessions.get(playerId);
        if (holder != null) {
            finishExcludeMenu(event.getPlayer(), holder, true);
        }
        openSmartPackerForms.remove(playerId);
        pendingBedrockChestPacks.remove(playerId);
        pendingAutoPack.computeIfPresent(playerId, (id, pending) -> pending.player == event.getPlayer() ? null : pending);
        packInProgress.computeIfPresent(playerId, (id, running) -> running.player() == event.getPlayer() ? null : running);
        lastAutoPackTicks.remove(playerId);
        lastAutoInventoryFullMessageTicks.remove(playerId);
    }

    public void executePack(final Player player) {
        executePack(player, PackRequest.manual());
    }

    private void executePack(final Player player, final PackRequest request) {
        startPack(new RunningPack(player, request, new PackExecution(), null), null);
    }

    private void startPack(final RunningPack running, final CraftingRequirementState initialCraftingState) {
        Player player = running.player();
        UUID playerId = player.getUniqueId();
        if (!isActiveSession(player)) {
            return;
        }
        if (packInProgress.putIfAbsent(playerId, running) != null) {
            if (!running.request().automatic()) {
                player.sendMessage(Component.text("SmartPack is already running.", NamedTextColor.YELLOW));
            }
            return;
        }
        if (running.request().automatic()) {
            lastAutoPackTicks.put(playerId, (long) Bukkit.getCurrentTick());
        }
        continuePackExecution(running, initialCraftingState);
    }

    private boolean isActiveSession(final Player player) {
        return player.isOnline() && player.isConnected();
    }

    private void continuePackExecution(final RunningPack running, final CraftingRequirementState initialCraftingState) {
        Player player = running.player();
        UUID playerId = player.getUniqueId();
        if (packInProgress.get(playerId) != running) {
            return;
        }
        if (!isActiveSession(player)) {
            cleanupPackExecution(running);
            return;
        }

        PackRequest request = running.request();
        PackExecution execution = running.execution();
        try {
            if (request.chestTarget() && !isAuthorizedChestRequest(player, request)) {
                cleanupPackExecution(running);
                return;
            }

            // The first automatic pass can use the state checked by the queue in this callback.
            CraftingRequirementState craftingState = initialCraftingState != null
                    ? initialCraftingState : getCraftingRequirementState(player);
            if (running.auto() != null && initialCraftingState == null && !canRunAutoPack(running.auto(), craftingState)) {
                cleanupPackExecution(running);
                return;
            }
            if (!craftingState.valid()) {
                if (!request.automatic()) {
                    player.sendMessage(craftingState.failureMessage());
                }
                cleanupPackExecution(running);
                return;
            }

            boolean checkForPackNoise = request.fromCommand() && !execution.packedRecipeWithoutSmallRecipeBypass
                    && !craftingState.hasNearbyTable()
                    && plugin.getConfig().getBoolean("activation.noise_without_crafting_table", false);
            PendingAutoPack pending = pendingAutoPack.get(playerId);
            PackResult result = pack(player, request.targetInventory(player), craftingState, execution, request);
            if (!request.chestTarget() && pending != null && pending.player == player && pending.ready
                    && !result.blockedByCraftingRequirement()
                    && (execution.nextRunExclusions == null || execution.nextRunExclusions.isEmpty())
                    && canRunAutoPack(pending, craftingState)) {
                // This pass sees the inventory after the trigger's delay has elapsed.
                pendingAutoPack.remove(playerId, pending);
            }
            execution.merge(result);

            if (checkForPackNoise && execution.packedRecipeWithoutSmallRecipeBypass) {
                playPackNoiseIfAwayFromCraftingTable(player);
            }

            if (request.settleInventory()) {
                if (result.packedItems() || result.inventoryChangedDuringRun()) {
                    execution.resetSettleTicks();
                    scheduleNextPackExecution(running);
                    return;
                }
                if (execution.shouldWaitForInventoryToSettle()) {
                    execution.consumeSettleTick();
                    scheduleNextPackExecution(running);
                    return;
                }
            }

            finishPackExecution(player, craftingState, execution, result, request);
            cleanupPackExecution(running);
        } catch (RuntimeException exception) {
            cleanupPackExecution(running);
            throw exception;
        }
    }

    private void scheduleNextPackExecution(final RunningPack running) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> continuePackExecution(running, null), PACK_PASS_DELAY_TICKS);
    }

    private void finishPackExecution(
            final Player player,
            final CraftingRequirementState craftingState,
            final PackExecution execution,
            final PackResult finalResult,
            final PackRequest request
    ) {
        if (!request.chestTarget() && execution.nexus != null) {
            execution.nexus.deposit(plugin, player);
        }
        if (request.automatic()) {
            sendAutoPackFeedback(player, execution, finalResult);
            return;
        }

        if (!execution.hasSuccessfulConversions()) {
            if (!finalResult.inventoryFailures().isEmpty()) {
                sendInventoryFullFeedback(player, finalResult);
                sendSkippedExcludedMaterialsMessage(player, finalResult.skippedMaterials());
                return;
            }

            if (execution.blockedByCraftingRequirement) {
                player.sendMessage(buildCraftingRequirementFailureMessage(craftingState));
                sendCraftingTableInventoryHint(player, craftingState);
                sendSkippedExcludedMaterialsMessage(player, finalResult.skippedMaterials());
                return;
            }

            if (!execution.hadValidAttempt) {
                String messagePath = request.chestTarget()
                        ? "message.error.chest_nothing_to_pack"
                        : "message.error.nothing_to_pack";
                String fallback = request.chestTarget()
                        ? "Chest does not have any valid materials to pack."
                        : "You do not have any valid materials to pack.";
                String message = getMessage(
                        messagePath,
                        fallback
                );
                player.sendMessage(message);
            }

            sendSkippedExcludedMaterialsMessage(player, finalResult.skippedMaterials());
            return;
        }

        Map<Material, OriginSummary> originSummaries = execution.buildOriginSummaries();
        sendPackListMessages(player, originSummaries);

        int totalInputCount = countOriginSummaryInputs(originSummaries);
        int totalOutputCount = countOriginSummaryOutputs(originSummaries);
        String packedItems = formatMaterialTotals(buildCombinedOriginTotals(originSummaries));

        String message = buildPackSummaryMessage(totalInputCount, totalOutputCount, packedItems);

        player.sendMessage(message);

        if (execution.usedSmallRecipeBypass && execution.blockedByCraftingRequirement) {
            String hint = getMessage(
                    "message.info.more_available_at_crafting_table",
                    "More materials can be packed at a crafting table."
            );
            player.sendMessage(hint);
            sendCraftingTableInventoryHint(player, craftingState);
        }

        if (!finalResult.inventoryFailures().isEmpty()) {
            sendInventoryFullFeedback(player, finalResult);
        }

        sendSkippedExcludedMaterialsMessage(player, finalResult.skippedMaterials());
    }

    private void cleanupPackExecution(final RunningPack running) {
        UUID playerId = running.player().getUniqueId();
        if (!packInProgress.remove(playerId, running)) {
            return;
        }
        PendingAutoPack pending = pendingAutoPack.get(playerId);
        if (pending != null && pending.player == running.player() && pending.ready) {
            // Give the completed run back its stack before attempting the single deferred request.
            Bukkit.getScheduler().runTask(plugin, () -> runQueuedAutoPack(pending));
        }
    }

    private void queueAutoPack(final Player player, final AutoPackTrigger trigger) {
        if (player == null || !isActiveSession(player) || !isAutoPackTriggerEnabled(trigger) || !canAutoPack(player)) {
            return;
        }

        UUID playerId = player.getUniqueId();
        PendingAutoPack pending = pendingAutoPack.get(playerId);
        if (pending != null && pending.player == player) {
            pending.triggers.add(trigger);
            return;
        }

        PendingAutoPack queued = new PendingAutoPack(player, trigger);
        pendingAutoPack.put(playerId, queued);
        long delayTicks = Math.max(1L, plugin.getConfig().getLong("auto_pack.delay_ticks", 2L));
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            queued.ready = true;
            runQueuedAutoPack(queued);
        }, delayTicks);
    }

    private void runQueuedAutoPack(final PendingAutoPack pending) {
        UUID playerId = pending.player.getUniqueId();
        if (pendingAutoPack.get(playerId) != pending) {
            return;
        }
        if (!isActiveSession(pending.player)) {
            pendingAutoPack.remove(playerId, pending);
            return;
        }
        CraftingRequirementState craftingState = getCraftingRequirementState(pending.player);
        if (!canRunAutoPack(pending, craftingState)) {
            pendingAutoPack.remove(playerId, pending);
            return;
        }
        if (packInProgress.containsKey(playerId)) {
            pending.waitedForPack = true;
            return;
        }
        long cooldownRemaining = getRemainingAutoPackCooldownTicks(playerId);
        if (cooldownRemaining > 0 && pending.waitedForPack && !pending.waitedForCooldown) {
            pending.waitedForCooldown = true;
            pending.ready = false;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                pending.ready = true;
                runQueuedAutoPack(pending);
            }, cooldownRemaining);
            return;
        }
        pendingAutoPack.remove(playerId, pending);
        if (cooldownRemaining == 0) {
            startPack(new RunningPack(pending.player, PackRequest.auto(), new PackExecution(), pending), craftingState);
        }
    }

    private boolean canRunAutoPack(final PendingAutoPack pending, final CraftingRequirementState craftingState) {
        return canAutoPack(pending.player) && pending.triggers.stream().anyMatch(trigger ->
                isAutoPackTriggerEnabled(trigger) && switch (trigger) {
                    case CRAFTING_TABLE_PLACE, CRAFTING_TABLE_NEARBY -> craftingState.hasNearbyTable();
                    case PICKUP, JOIN -> true;
                });
    }

    private boolean isAutoPackTriggerEnabled(final AutoPackTrigger trigger) {
        if (!plugin.getConfig().getBoolean("auto_pack.enabled", false)) {
            return false;
        }

        return plugin.getConfig().getBoolean("auto_pack.triggers." + trigger.configKey(), trigger.defaultEnabled());
    }

    private boolean canAutoPack(final Player player) {
        if (plugin.isSmartPackerCooldownModeEnabled()) {
            return false;
        }

        if (!plugin.getConfig().getBoolean("auto_pack.enabled", false)) {
            return false;
        }

        if (!plugin.isAutoPackEnabledForPlayer(player.getUniqueId())) {
            return false;
        }

        if (!player.hasPermission("smartpack.use") || !player.hasPermission("smartpack.auto")) {
            return false;
        }

        if (plugin.isSmartPackerItemModeEnabled()) {
            return !plugin.getConfig().getBoolean("auto_pack.smart_packer_item.require_item", true)
                    || plugin.hasSmartPackerItem(player.getInventory().getStorageContents());
        }

        return true;
    }

    private boolean shouldCheckNearbyCraftingTableAutoTrigger(
            final Player player,
            final AutoPackTrigger trigger
    ) {
        if (plugin.isSmartPackerItemModeEnabled()) {
            return false;
        }

        if (!isAutoPackTriggerEnabled(trigger) || !canAutoPack(player)) {
            return false;
        }

        CraftingTableMode mode = getConfiguredCraftingTableMode();
        if (mode == CraftingTableMode.NEARBY_ONLY) {
            return true;
        }

        if (mode == CraftingTableMode.INVENTORY_OR_NEARBY) {
            return !hasCraftingTableInInventory(player.getInventory());
        }

        return false;
    }

    private void toggleAutoPackFromSmartPackerItem(final Player player) {
        setSmartPackerAutoMode(player, !plugin.isAutoPackEnabledForPlayer(player.getUniqueId()));
    }

    private void setSmartPackerAutoMode(final Player player, final boolean enabled) {
        if (!canChangeSmartPackerAutoMode(player) || plugin.isAutoPackEnabledForPlayer(player.getUniqueId()) == enabled) {
            return;
        }
        plugin.setAutoPackEnabledForPlayer(player.getUniqueId(), enabled);
        refreshSmartPackerItems(player);
        sendAutoPackToggleMessage(player, enabled);
    }

    private boolean canChangeSmartPackerAutoMode(final Player player) {
        if (!hasAutoPackPermission(player)) {
            player.sendMessage(getMessage(
                    "message.error.no_permission",
                    "You do not have permission to use this command."
            ));
            return false;
        }

        if (!isAutoPackAvailableInCurrentMode()) {
            sendAutoPackUnavailable(player);
            return false;
        }

        return true;
    }

    private boolean hasAutoPackPermission(final CommandSender sender) {
        return sender.hasPermission("smartpack.use") && sender.hasPermission("smartpack.auto");
    }

    private boolean isAutoPackAvailableInCurrentMode() {
        if (plugin.isSmartPackerCooldownModeEnabled()) {
            return false;
        }

        if (!plugin.getConfig().getBoolean("auto_pack.enabled", false)) {
            return false;
        }

        return true;
    }

    private void sendAutoPackUnavailable(final Player player) {
        if (plugin.isSmartPackerCooldownModeEnabled()) {
            player.sendMessage(getMessage(
                    "message.info.auto_pack_cooldown_mode_disabled",
                    "Auto-pack is disabled while Smart Packer cooldown mode is enabled."
            ));
            return;
        }

        player.sendMessage(getMessage(
                "message.info.auto_pack_unavailable",
                "Auto-pack is disabled on this server."
        ));
    }

    private void sendAutoPackUnavailableForCommand(final Player player) {
        if (plugin.isSmartPackerCooldownModeEnabled()) {
            sendAutoPackUnavailable(player);
            return;
        }

        if (!plugin.getConfig().getBoolean("auto_pack.enabled", false)) {
            sendAutoPackUnavailable(player);
            return;
        }

        if (plugin.isSmartPackerItemModeEnabled()) {
            player.sendMessage(getMessage(
                    "message.info.auto_pack_smart_packer_item_required",
                    "Auto mode must be enabled through the Smart Packer item."
            ));
            return;
        }

        sendAutoPackUnavailable(player);
    }

    private void sendAutoPackToggleMessage(final Player player, final boolean enabled) {
        String messagePath = enabled
                ? "message.info.auto_pack_enabled"
                : "message.info.auto_pack_disabled";
        String fallback = enabled
                ? "Auto-pack enabled."
                : "Auto-pack disabled.";

        player.sendMessage(getMessage(messagePath, fallback));
    }

    private long getRemainingAutoPackCooldownTicks(final UUID playerId) {
        long cooldownTicks = Math.max(0L, plugin.getConfig().getLong("auto_pack.cooldown_ticks", 10L));
        if (cooldownTicks <= 0L) {
            return 0L;
        }

        long currentTick = Bukkit.getCurrentTick();
        Long lastRunTick = lastAutoPackTicks.get(playerId);
        return lastRunTick == null ? 0L : Math.max(0L, cooldownTicks - (currentTick - lastRunTick));
    }

    private CraftingRequirementState getCraftingRequirementState(final Player player) {
        boolean bypassForSmallRecipes = plugin.getConfig().getBoolean(
                "requirements.bypass_crafting_table_for_small_recipes",
                true
        );
        int bypassMaxRatioIn = Math.max(0, plugin.getConfig().getInt(
                "requirements.small_recipe_bypass_max_ratio_in",
                4
        ));

        if (plugin.isSmartPackerItemModeEnabled()) {
            return new CraftingRequirementState(
                    true,
                    "",
                    CraftingTableMode.DISABLED,
                    0,
                    false,
                    false,
                    bypassForSmallRecipes,
                    bypassMaxRatioIn
            );
        }

        String rawMode = plugin.getConfig().getString("requirements.crafting_table_mode", "DISABLED");
        int range = getCraftingTableRange();

        CraftingTableMode mode = CraftingTableMode.fromString(rawMode);
        if (mode == null) {
            plugin.getLogger().warning("Invalid requirements.crafting_table_mode value: " + rawMode);

            String message = getMessage(
                    "message.error.invalid_crafting_table_mode",
                    "This plugin is misconfigured: invalid crafting table mode '[mode]'. Please contact an admin."
            ).replace("[mode]", String.valueOf(rawMode));

            return new CraftingRequirementState(
                    false,
                    message,
                    CraftingTableMode.DISABLED,
                    range,
                    false,
                    false,
                    bypassForSmallRecipes,
                    bypassMaxRatioIn
            );
        }

        boolean hasInventoryTable = usesInventoryCraftingTableRequirement(mode)
                && hasCraftingTableInInventory(player.getInventory());
        boolean hasNearbyTable = switch (mode) {
            case NEARBY_ONLY -> isNearCraftingTable(player, range);
            case INVENTORY_OR_NEARBY -> !hasInventoryTable && isNearCraftingTable(player, range);
            case DISABLED, INVENTORY_ONLY -> false;
        };

        return new CraftingRequirementState(
                true,
                "",
                mode,
                range,
                hasInventoryTable,
                hasNearbyTable,
                bypassForSmallRecipes,
                bypassMaxRatioIn
        );
    }

    private CraftingTableMode getConfiguredCraftingTableMode() {
        String rawMode = plugin.getConfig().getString("requirements.crafting_table_mode", "DISABLED");
        return CraftingTableMode.fromString(rawMode);
    }

    private int getCraftingTableRange() {
        return Math.clamp(plugin.getConfig().getInt("requirements.crafting_table_range", 5), 0, MAX_CRAFTING_TABLE_RANGE);
    }

    private void playPackNoiseIfAwayFromCraftingTable(final Player player) {
        Location location = player.getLocation();
        if (isNearCraftingTable(location, getCraftingTableRange())) {
            return;
        }

        World world = player.getWorld();
        world.playSound(location, Sound.BLOCK_SMITHING_TABLE_USE, SoundCategory.BLOCKS, 1.0f, 1.0f);
        world.sendGameEvent(player, GameEvent.BLOCK_ACTIVATE, location.toVector());
    }

    private boolean usesInventoryCraftingTableRequirement(final CraftingTableMode mode) {
        return mode == CraftingTableMode.INVENTORY_ONLY || mode == CraftingTableMode.INVENTORY_OR_NEARBY;
    }

    private boolean hasCraftingTableInInventory(final PlayerInventory inventory) {
        return findCraftingTable(inventory, getCraftingTableContainers(), false) != null;
    }

    private CraftingTableContainers getCraftingTableContainers() {
        var config = plugin.getConfig();
        return new CraftingTableContainers(
                config.getBoolean("requirements.crafting_table_check_bundles", false),
                config.getBoolean("requirements.crafting_table_check_shulker_boxes", false)
        );
    }

    private CraftingTableLocation findCraftingTable(
            final PlayerInventory inventory, final CraftingTableContainers containers, final boolean inspectIneligible
    ) {
        for (ItemStack item : inventory.getStorageContents()) {
            CraftingTableLocation location = findCraftingTable(item, containers, inspectIneligible);
            if (location != null) {
                return location;
            }
        }
        return null;
    }

    private CraftingTableLocation findCraftingTable(
            final ItemStack item, final CraftingTableContainers containers, final boolean inspectIneligible
    ) {
        if (item == null || item.isEmpty()) {
            return null;
        }

        Material type = item.getType();
        if (type == Material.CRAFTING_TABLE) {
            return CraftingTableLocation.ELIGIBLE;
        }

        Iterable<ItemStack> contents;
        CraftingTableLocation blockedBy;
        if ((containers.bundles() || inspectIneligible) && Tag.ITEMS_BUNDLES.isTagged(type)
                && item.getItemMeta() instanceof BundleMeta bundle) {
            contents = bundle.getItems();
            blockedBy = containers.bundles() ? null : CraftingTableLocation.INELIGIBLE_BUNDLE;
        } else if ((containers.shulkerBoxes() || inspectIneligible) && Tag.ITEMS_SHULKER_BOXES.isTagged(type)
                && item.getItemMeta() instanceof BlockStateMeta shulker && shulker.hasBlockState()
                && shulker.getBlockState() instanceof ShulkerBox box) {
            contents = Arrays.asList(box.getSnapshotInventory().getStorageContents());
            blockedBy = containers.shulkerBoxes() ? null : CraftingTableLocation.INELIGIBLE_SHULKER_BOX;
        } else {
            return null;
        }

        for (ItemStack content : contents) {
            CraftingTableLocation location = findCraftingTable(content, containers, inspectIneligible);
            if (location != null) {
                return blockedBy == null ? location : blockedBy;
            }
        }
        return null;
    }

    private boolean isNearCraftingTable(final Player player, final int range) {
        return isNearCraftingTable(player.getLocation(), range);
    }

    private boolean isNearCraftingTable(final Location location, final int range) {
        if (location == null || location.getWorld() == null) {
            return false;
        }

        World world = location.getWorld();

        int baseX = location.getBlockX();
        int baseY = location.getBlockY();
        int baseZ = location.getBlockZ();
        int maxDistanceSquared = range * range;
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight() - 1;
        if (baseY + range < minY || baseY - range > maxY) {
            return false;
        }
        int minX = baseX - range;
        int maxX = baseX + range;
        int minZ = baseZ - range;
        int maxZ = baseZ + range;
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }
                int chunkStartX = chunkX << 4;
                int chunkStartZ = chunkZ << 4;
                for (int x = Math.max(minX, chunkStartX); x <= Math.min(maxX, chunkStartX + 15); x++) {
                    int dx = x - baseX;
                    for (int z = Math.max(minZ, chunkStartZ); z <= Math.min(maxZ, chunkStartZ + 15); z++) {
                        int dz = z - baseZ;
                        int remaining = maxDistanceSquared - dx * dx - dz * dz;
                        if (remaining < 0) {
                            continue;
                        }
                        int height = (int) Math.sqrt(remaining);
                        for (int y = Math.max(minY, baseY - height); y <= Math.min(maxY, baseY + height); y++) {
                            if (world.getBlockAt(x, y, z).getType() == Material.CRAFTING_TABLE) {
                                return true;
                            }
                        }
                    }
                }
            }
        }

        return false;
    }

    private boolean hasChangedBlock(final Location from, final Location to) {
        if (from == null || to == null) {
            return true;
        }

        if (!Objects.equals(from.getWorld(), to.getWorld())) {
            return true;
        }

        return from.getBlockX() != to.getBlockX()
                || from.getBlockY() != to.getBlockY()
                || from.getBlockZ() != to.getBlockZ();
    }

    private boolean isCraftingRequirementSatisfiedForRecipe(
            final CraftingRequirementState craftingState,
            final int ratioIn
    ) {
        if (craftingState.mode() == CraftingTableMode.DISABLED) {
            return true;
        }

        if (craftingState.qualifiesForSmallRecipeBypass(ratioIn)) {
            return true;
        }

        return switch (craftingState.mode()) {
            case DISABLED -> true;
            case INVENTORY_ONLY -> craftingState.hasInventoryTable();
            case NEARBY_ONLY -> craftingState.hasNearbyTable();
            case INVENTORY_OR_NEARBY -> craftingState.hasInventoryTable() || craftingState.hasNearbyTable();
        };
    }

    private String buildCraftingRequirementFailureMessage(final CraftingRequirementState craftingState) {
        return switch (craftingState.mode()) {
            case DISABLED -> "";
            case INVENTORY_ONLY -> getMessage(
                    "message.error.crafting_table_required_inventory",
                    "You must have a crafting table in your inventory to use this command."
            );
            case NEARBY_ONLY -> getMessage(
                    "message.error.crafting_table_required_nearby",
                    "You must be within [range] blocks of a crafting table to use this command."
            ).replace("[range]", String.valueOf(craftingState.range()));
            case INVENTORY_OR_NEARBY -> getMessage(
                    "message.error.crafting_table_required_inventory_or_nearby",
                    "You need a crafting table to use this command. Put one in your inventory or stand within [range] blocks of one."
            ).replace("[range]", String.valueOf(craftingState.range()));
        };
    }

    private void sendCraftingTableInventoryHint(final Player player, final CraftingRequirementState craftingState) {
        if (!usesInventoryCraftingTableRequirement(craftingState.mode())
                || craftingState.hasInventoryTable() || craftingState.hasNearbyTable()) {
            return;
        }

        CraftingTableContainers containers = getCraftingTableContainers();
        CraftingTableLocation location = findCraftingTable(player.getInventory(), containers, true);
        String hint;
        if (location == CraftingTableLocation.INELIGIBLE_BUNDLE) {
            hint = containers.shulkerBoxes()
                    ? getMessage("message.info.crafting_table_in_ineligible_bundle_shulker_box_allowed",
                            "§eYour crafting table is inside a bundle. Take it out and carry it loose or in a shulker box.")
                    : getMessage("message.info.crafting_table_in_ineligible_bundle",
                            "§eYour crafting table is inside a bundle. Take it out and keep it loose in your inventory to pack these materials.");
        } else if (location == CraftingTableLocation.INELIGIBLE_SHULKER_BOX) {
            hint = containers.bundles()
                    ? getMessage("message.info.crafting_table_in_ineligible_shulker_box_bundle_allowed",
                            "§eYour crafting table is inside a shulker box. Take it out and carry it loose or in a bundle.")
                    : getMessage("message.info.crafting_table_in_ineligible_shulker_box",
                            "§eYour crafting table is inside a shulker box. Take it out and keep it loose in your inventory to pack these materials.");
        } else if (containers.bundles() && containers.shulkerBoxes()) {
            hint = getMessage("message.info.crafting_table_inventory_bundles_and_shulker_boxes",
                    "§7A loose crafting table or one inside a carried bundle or shulker box counts.");
        } else if (containers.bundles()) {
            hint = getMessage("message.info.crafting_table_inventory_bundles",
                    "§7A loose crafting table or one inside a carried bundle counts.");
        } else if (containers.shulkerBoxes()) {
            hint = getMessage("message.info.crafting_table_inventory_shulker_boxes",
                    "§7A loose crafting table or one inside a carried shulker box counts.");
        } else {
            hint = getMessage("message.info.crafting_table_inventory_loose",
                    "§7Keep the crafting table loose in your inventory.");
        }
        player.sendMessage(hint);
    }

    private PackResult pack(
            final Player player,
            final Inventory inventory,
            final CraftingRequirementState craftingState,
            final PackExecution execution,
            final PackRequest request
    ) {
        List<PackRule> rules = plugin.getEffectivePackRules();
        UUID playerId = player.getUniqueId();
        if (execution.nextRunExclusions == null) {
            execution.nextRunExclusions = plugin.consumePackInputsExcludedNextRun(playerId);
        }
        Predicate<Material> excluded = input -> plugin.isPackInputExcluded(playerId, input)
                || execution.nextRunExclusions.contains(input);

        if (!request.chestTarget() && execution.nexus == null && Bukkit.getPluginManager().isPluginEnabled("BlockNexus")) {
            execution.nexus = new PackedBlocks();
        }
        execution.syncTrackedInventory(
                countContentsByMaterial(inventory.getStorageContents()),
                collectTrackableInputMaterials(rules, excluded)
        );

        boolean packedItems = false;
        boolean hadValidAttempt = false;
        boolean blockedByCraftingRequirement = false;
        boolean usedSmallRecipeBypass = false;
        boolean inventoryChangedDuringRun = false;

        // A successful rule consumes every complete batch. It can run again only after an
        // upstream success. With one outgoing edge per material, N rules admit at most N(N+1)/2 successes.
        long maxPasses = (long) rules.size() * (rules.size() + 1L) / 2;
        for (long pass = 0; pass < maxPasses; pass++) {
            PassResult passResult = runPackPass(
                    inventory,
                    rules,
                    craftingState,
                    execution,
                    excluded
            );

            packedItems |= passResult.madeAnyChange();
            hadValidAttempt |= passResult.hadValidAttempt();
            blockedByCraftingRequirement |= passResult.blockedByCraftingRequirement();
            usedSmallRecipeBypass |= passResult.usedSmallRecipeBypass();
            inventoryChangedDuringRun |= passResult.inventoryChangedDuringPass();

            if (!passResult.madeAnyChange()) {
                break;
            }
        }

        FailureSummary finalFailureSummary = evaluateRemainingInventoryFailures(
                player,
                inventory,
                rules,
                craftingState,
                request.includeNearbyPickups() && !request.automatic(),
                excluded
        );
        List<SkippedMaterial> skippedMaterials = collectSkippedExcludedMaterialsForRun(
                inventory,
                rules,
                excluded
        );

        return new PackResult(
                packedItems,
                hadValidAttempt,
                blockedByCraftingRequirement,
                usedSmallRecipeBypass,
                inventoryChangedDuringRun,
                finalFailureSummary.slotsToUnblock(),
                finalFailureSummary.nearbyPickupSlots(),
                finalFailureSummary.failures(),
                skippedMaterials
        );
    }

    private PassResult runPackPass(
            final Inventory inventory,
            final List<PackRule> rules,
            final CraftingRequirementState craftingState,
            final PackExecution execution,
            final Predicate<Material> excluded
    ) {
        Map<Material, Integer> itemCounts = countContentsByMaterial(inventory.getStorageContents());

        boolean hadValidAttempt = false;
        boolean madeAnyChange = false;
        boolean blockedByCraftingRequirement = false;
        boolean usedSmallRecipeBypass = false;
        boolean inventoryChangedDuringPass = false;

        for (PackRule rule : rules) {
            Material input = rule.input();
            if (excluded.test(input)) {
                continue;
            }
            int ratioIn = rule.ratioIn();

            int available = itemCounts.getOrDefault(input, 0);
            if (available < ratioIn) {
                continue;
            }

            hadValidAttempt = true;

            if (!isCraftingRequirementSatisfiedForRecipe(craftingState, ratioIn)) {
                blockedByCraftingRequirement = true;
                continue;
            }

            AttemptResult attempt = tryPack(inventory, rule, execution.nexus);

            if (attempt.inventoryChanged()) {
                inventoryChangedDuringPass = true;
                itemCounts = countContentsByMaterial(inventory.getStorageContents());
                continue;
            }

            if (attempt.produced() > 0) {
                madeAnyChange = true;

                if (craftingState.qualifiesForSmallRecipeBypass(ratioIn)) {
                    usedSmallRecipeBypass = true;
                } else {
                    execution.packedRecipeWithoutSmallRecipeBypass = true;
                }

                execution.recordSuccessfulConversion(
                        input,
                        rule.output(),
                        ratioIn,
                        rule.ratioOut(),
                        attempt.inputConsumed(),
                        attempt.produced()
                );
                itemCounts = countContentsByMaterial(inventory.getStorageContents());
            }
        }

        return new PassResult(
                hadValidAttempt,
                madeAnyChange,
                blockedByCraftingRequirement,
                usedSmallRecipeBypass,
                inventoryChangedDuringPass
        );
    }

    private FailureSummary evaluateRemainingInventoryFailures(
            final Player player,
            final Inventory inventory,
            final List<PackRule> rules,
            final CraftingRequirementState craftingState,
            final boolean includeNearbyPickups,
            final Predicate<Material> excluded
    ) {
        ItemStack[] contents = inventory.getStorageContents();
        int stackLimit = inventory.getMaxStackSize();
        Map<Material, InventoryFailure> failures = new EnumMap<>(Material.class);
        int slotsToUnblock = Integer.MAX_VALUE;

        for (PackRule rule : rules) {
            Material input = rule.input();
            if (excluded.test(input)
                    || !isCraftingRequirementSatisfiedForRecipe(craftingState, rule.ratioIn())) {
                continue;
            }

            PackingPlan plan = simulatePacking(contents, stackLimit, rule);
            if (plan.additionalSlotsNeeded() > 0) {
                slotsToUnblock = Math.min(slotsToUnblock, plan.additionalSlotsNeeded());
                failures.put(input, new InventoryFailure(plan.availableInput(), input, plan.outputProduced(),
                        rule.output(), plan.availableInput() - plan.inputConsumed()));
            }
        }

        if (failures.isEmpty()) {
            return new FailureSummary(0, 0, failures);
        }

        int pickupSlots = includeNearbyPickups
                ? estimateNearbyPickupSlots(player, contents, stackLimit, rules, craftingState, excluded)
                : 0;
        return new FailureSummary(slotsToUnblock, pickupSlots, failures);
    }

    private List<SkippedMaterial> collectSkippedExcludedMaterialsForRun(
            final Inventory inventory,
            final List<PackRule> rules,
            final Predicate<Material> excluded
    ) {
        Map<Material, Integer> itemCounts = countContentsByMaterial(inventory.getStorageContents());

        List<SkippedMaterial> skippedMaterials = new ArrayList<>();
        for (PackRule rule : rules) {
            Material input = rule.input();
            if (!excluded.test(input)) {
                continue;
            }

            int available = itemCounts.getOrDefault(input, 0);
            if (available <= 0) {
                continue;
            }

            skippedMaterials.add(new SkippedMaterial(available, input));
        }

        skippedMaterials.sort(Comparator.comparing(skippedMaterial -> getItemName(skippedMaterial.material())));
        return skippedMaterials;
    }

    private AttemptResult tryPack(final Inventory inventory, final PackRule rule) {
        return tryPack(inventory, rule, null);
    }

    private AttemptResult tryPack(final Inventory inventory, final PackRule rule, final PackedBlocks nexus) {
        ItemStack[] source = cloneContents(inventory.getStorageContents());
        int stackLimit = inventory.getMaxStackSize();
        PackingPlan plan = simulatePacking(source, stackLimit, rule);
        if (plan.packedContents() == null) {
            return new AttemptResult(0, 0, false);
        }

        if (inventory.getMaxStackSize() != stackLimit || !storageContentsMatch(source, inventory.getStorageContents())) {
            return new AttemptResult(0, 0, true);
        }

        inventory.setStorageContents(plan.packedContents());
        if (nexus != null) {
            nexus.record(source, plan.packedContents());
        }
        return new AttemptResult((int) plan.outputProduced(), (int) plan.inputConsumed(), false);
    }

    private static PackingPlan simulatePacking(
            final ItemStack[] source, final int inventoryStackLimit, final PackRule rule
    ) {
        ItemStack plainInput = ItemStack.of(rule.input());
        long availableInput = countMatchingItems(source, plainInput);
        long crafts = availableInput / rule.ratioIn();
        if (crafts == 0) {
            return new PackingPlan(availableInput, 0, 0, 0, null);
        }

        ItemStack plainOutput = ItemStack.of(rule.output());
        int maxStackSize = Math.max(0, Math.min(inventoryStackLimit, plainOutput.getMaxStackSize()));
        long toConsume = crafts * rule.ratioIn();
        long toProduce = multiplyCount(crafts, rule.ratioOut());
        long remainingInputToConsume = toConsume;
        long capacity = 0;
        for (ItemStack stack : source) {
            if (stack == null || stack.isEmpty()) {
                capacity += maxStackSize;
            } else if (matchesStack(stack, plainInput)) {
                int consumed = (int) Math.min(remainingInputToConsume, stack.getAmount());
                remainingInputToConsume -= consumed;
                if (consumed == stack.getAmount()) {
                    capacity += maxStackSize;
                }
            } else if (matchesStack(stack, plainOutput)) {
                capacity += outputStackSpace(stack, maxStackSize);
            }
        }

        int additionalSlots = slotsFor(Math.max(0, toProduce - capacity), maxStackSize);
        if (additionalSlots > 0 || toConsume > Integer.MAX_VALUE || toProduce > Integer.MAX_VALUE) {
            return new PackingPlan(availableInput, toConsume, toProduce, additionalSlots, null);
        }

        ItemStack[] packed = cloneContents(source);
        removeFromContents(packed, plainInput, (int) toConsume);
        addToContents(packed, plainOutput, (int) toProduce, maxStackSize);
        return new PackingPlan(availableInput, toConsume, toProduce, 0, packed);
    }

    private static long multiplyCount(final long crafts, final int itemsPerCraft) {
        return crafts > Long.MAX_VALUE / itemsPerCraft ? Long.MAX_VALUE : crafts * itemsPerCraft;
    }

    private static int slotsFor(final long amount, final int maxStackSize) {
        if (amount == 0) {
            return 0;
        }
        return maxStackSize <= 0 ? Integer.MAX_VALUE
                : (int) Math.min(Integer.MAX_VALUE, Math.ceilDiv(amount, maxStackSize));
    }

    private void sendInventoryFullMessages(final Player player, final Map<Material, InventoryFailure> failures) {
        if (!plugin.getConfig().getBoolean("display.list")) {
            return;
        }

        for (InventoryFailure failure : failures.values()) {
            String fullInput = formatItemAmount(failure.availableInput(), failure.inputMaterial());
            String result = formatPackResult(
                    failure.producedAmount(),
                    failure.producedMaterial(),
                    failure.leftoverInput(),
                    failure.inputMaterial()
            );

            String message = getMessage(
                    "message.error.inventory_full",
                    "Inventory full: [item1] → [item2]"
            ).replace("[item1]", fullInput)
             .replace("[item2]", result);

            message = normalizeDisplayArrows(message);

            player.sendMessage(message);
        }
    }

    private void sendPackListMessages(
            final Player player,
            final Map<Material, OriginSummary> originSummaries
    ) {
        if (!plugin.getConfig().getBoolean("display.list") || originSummaries.isEmpty()) {
            return;
        }

        List<Map.Entry<Material, OriginSummary>> entries = new ArrayList<>(originSummaries.entrySet());
        entries.sort(Comparator
                .<Map.Entry<Material, OriginSummary>>comparingInt(entry -> entry.getValue().initialInputAmount())
                .reversed()
                .thenComparing(entry -> getItemName(entry.getKey())));

        for (Map.Entry<Material, OriginSummary> entry : entries) {
            Material origin = entry.getKey();
            OriginSummary summary = entry.getValue();

            String item1 = formatItemAmount(summary.initialInputAmount(), origin);
            String item2 = formatMaterialTotals(summary.finalMaterialTotals());

            String message = getMessage(
                    "message.pack.item",
                    "[item1] → [item2]"
            ).replace("[item1]", item1)
             .replace("[item2]", item2);

            message = normalizeDisplayArrows(message);

            player.sendMessage(message);
        }
    }

    private int countOriginSummaryInputs(final Map<Material, OriginSummary> originSummaries) {
        int total = 0;
        for (OriginSummary summary : originSummaries.values()) {
            total += summary.initialInputAmount();
        }
        return total;
    }

    private int countOriginSummaryOutputs(final Map<Material, OriginSummary> originSummaries) {
        int total = 0;
        for (OriginSummary summary : originSummaries.values()) {
            total += summary.totalFinalItems();
        }
        return total;
    }

    private Map<Material, Integer> buildCombinedOriginTotals(final Map<Material, OriginSummary> originSummaries) {
        Map<Material, Integer> combinedTotals = new EnumMap<>(Material.class);
        for (OriginSummary summary : originSummaries.values()) {
            for (Map.Entry<Material, Integer> entry : summary.finalMaterialTotals().entrySet()) {
                combinedTotals.merge(entry.getKey(), entry.getValue(), Integer::sum);
            }
        }
        return combinedTotals;
    }

    private String buildPackSummaryMessage(
            final int totalInputCount,
            final int totalOutputCount,
            final String packedItems
    ) {
        String message = getMessage("message.pack.summary", "Packed [input] items down to [output].");
        if (message.contains("[items]") && !message.contains("[input]") && !message.contains("[output]")) {
            message = "Packed [input] items down to [output].";
        }

        return message
                .replace("[input]", String.valueOf(totalInputCount))
                .replace("[output]", String.valueOf(totalOutputCount))
                .replace("[items]", packedItems);
    }

    private void sendInventoryFullFeedback(final Player player, final PackResult result) {
        sendInventoryFullMessages(player, result.inventoryFailures());
        String summary = result.inventoryFailures().size() == 1
                ? getMessage("message.error.inventory_full_summary",
                        "Inventory full summary: [slots] additional slot(s) needed.")
                : getMessage("message.error.inventory_full_next",
                        "Free [slots] slot(s) to pack at least one remaining material.");
        player.sendMessage(summary.replace("[slots]", String.valueOf(result.slotsToUnblock())));

        if (result.nearbyPickupSlots() > 0) {
            String estimate = getMessage("message.error.inventory_full_pickup_estimate",
                    "Nearby drops may take about [slots] extra slot(s) after packing.");
            player.sendMessage(estimate.replace("[slots]", String.valueOf(result.nearbyPickupSlots())));
        }
    }

    private void sendSkippedExcludedMaterialsMessage(
            final Player player,
            final List<SkippedMaterial> skippedMaterials
    ) {
        if (skippedMaterials.isEmpty()) {
            return;
        }

        StringJoiner joiner = new StringJoiner(", ");
        for (SkippedMaterial skippedMaterial : skippedMaterials) {
            joiner.add(formatItemAmount(skippedMaterial.amount(), skippedMaterial.material()));
        }

        String message = getMessage(
                "message.info.skipped_excluded_materials",
                "Skipped excluded materials in your inventory: [items]."
        ).replace("[items]", joiner.toString());

        player.sendMessage(message);
    }

    private void sendAutoPackFeedback(
            final Player player,
            final PackExecution execution,
            final PackResult finalResult
    ) {
        if (!finalResult.inventoryFailures().isEmpty() && plugin.getConfig().getBoolean(
                "auto_pack.feedback.inventory_full_actionbar",
                true
        )) {
            if (shouldSendAutoInventoryFullMessage(player.getUniqueId())) {
                String message = finalResult.inventoryFailures().size() == 1
                        ? getMessage("message.auto_pack.inventory_full_actionbar",
                                "§6Pack blocked: need [slots] more slot(s).")
                        : getMessage("message.auto_pack.inventory_full_next_actionbar",
                                "§6Free [slots] slot(s) to pack at least one remaining material.");
                sendActionBar(player, message.replace("[slots]", String.valueOf(finalResult.slotsToUnblock())));
            }
            return;
        }

        if (!execution.hasSuccessfulConversions()
                || !plugin.getConfig().getBoolean("auto_pack.feedback.success_actionbar", true)) {
            return;
        }

        Map<Material, OriginSummary> originSummaries = execution.buildOriginSummaries();
        int totalInputCount = countOriginSummaryInputs(originSummaries);
        int totalOutputCount = countOriginSummaryOutputs(originSummaries);
        String packedItems = formatMaterialTotals(buildCombinedOriginTotals(originSummaries));

        String message = getMessage(
                "message.auto_pack.actionbar",
                "§aPacked into [items]."
        ).replace("[input]", String.valueOf(totalInputCount))
         .replace("[output]", String.valueOf(totalOutputCount))
         .replace("[items]", packedItems);

        sendActionBar(player, message);
    }

    private boolean shouldSendAutoInventoryFullMessage(final UUID playerId) {
        long cooldownTicks = Math.max(
                0L,
                plugin.getConfig().getLong("auto_pack.feedback.inventory_full_cooldown_ticks", 100L)
        );
        if (cooldownTicks <= 0L) {
            return true;
        }

        long currentTick = Bukkit.getCurrentTick();
        Long lastMessageTick = lastAutoInventoryFullMessageTicks.get(playerId);
        if (lastMessageTick != null && currentTick - lastMessageTick < cooldownTicks) {
            return false;
        }

        lastAutoInventoryFullMessageTicks.put(playerId, currentTick);
        return true;
    }

    private void sendActionBar(final Player player, final String message) {
        player.sendActionBar(LegacyComponentSerializer.legacySection().deserialize(normalizeDisplayArrows(message)));
    }

    private void sendSmartPackerCooldownReadyMessage(final Player player) {
        String message = getMessage(
                "message.info.smart_packer_cooldown_ready",
                "§aSmart Packer ready."
        );

        sendActionBar(player, message);
    }

    private void sendExclusionChangesAppliedMessage(final Player player) {
        player.sendMessage(Component.text("Exclusion changes applied.", NamedTextColor.GREEN));
    }

    private void applyExcludeMenuChanges(final Player player, final ExcludeMenuSession session) {
        UUID playerId = player.getUniqueId();
        Set<Material> previousPersistent = plugin.getPackInputExcludedPersistentSnapshot(playerId);
        Set<Material> previousNextRun = plugin.getPackInputExcludedNextRunSnapshot(playerId);
        Set<Material> currentPersistent = mergeExcludeMenuDraft(previousPersistent, session.initialPersistent, session.persistent);
        Set<Material> currentNextRun = mergeExcludeMenuDraft(previousNextRun, session.initialNextRun, session.nextRun);
        if (!currentPersistent.equals(previousPersistent)) {
            plugin.replacePackInputExcludedPersistent(playerId, currentPersistent);
            plugin.savePackInputExcludedPersistentAsync(playerId);
        }
        if (!currentNextRun.equals(previousNextRun)) {
            plugin.replacePackInputExcludedNextRun(playerId, currentNextRun);
        }

        Set<Material> materials = new HashSet<>(previousPersistent);
        materials.addAll(previousNextRun);
        materials.addAll(currentPersistent);
        materials.addAll(currentNextRun);
        List<Material> sortedMaterials = new ArrayList<>(materials);
        sortedMaterials.sort(Comparator.comparing(this::getItemName));

        // Report only the final changes, not intermediate toggles or discarded edits.
        for (Material material : sortedMaterials) {
            boolean persistent = currentPersistent.contains(material);
            if (persistent != previousPersistent.contains(material)) {
                player.sendMessage(Component.text(getItemName(material), persistent ? NamedTextColor.RED : NamedTextColor.GREEN)
                        .append(Component.text(persistent
                                ? " is now excluded from all pack runs."
                                : " is no longer persistently excluded.", NamedTextColor.GRAY)));
            }
            if (!persistent && currentNextRun.contains(material) != previousNextRun.contains(material)) {
                boolean nextRun = currentNextRun.contains(material);
                player.sendMessage(Component.text(getItemName(material), nextRun ? NamedTextColor.YELLOW : NamedTextColor.GREEN)
                        .append(Component.text(nextRun
                                ? " will be skipped on the next pack run only."
                                : " will no longer be skipped on the next pack run.", NamedTextColor.GRAY)));
            }
        }

        sendExclusionChangesAppliedMessage(player);
    }

    private static Set<Material> mergeExcludeMenuDraft(
            final Set<Material> current,
            final Set<Material> initial,
            final Set<Material> draft
    ) {
        Set<Material> merged = new HashSet<>(current);
        for (Material material : initial) {
            if (!draft.contains(material)) {
                merged.remove(material);
            }
        }
        for (Material material : draft) {
            if (!initial.contains(material)) {
                merged.add(material);
            }
        }
        return merged;
    }

    private int estimateNearbyPickupSlots(
            final Player player,
            final ItemStack[] contents,
            final int inventoryStackLimit,
            final List<PackRule> rules,
            final CraftingRequirementState craftingState,
            final Predicate<Material> excluded
    ) {
        if (player == null || !plugin.getConfig().getBoolean("inventory_full.include_nearby_pickups", true)) {
            return 0;
        }

        double radius = Math.min(MAX_PICKUP_ESTIMATE_RADIUS,
                plugin.getConfig().getDouble("inventory_full.pickup_radius", 2.0D));
        if (!(radius > 0.0D)) {
            return 0;
        }

        Map<Material, Long> pickups = new EnumMap<>(Material.class);
        Location location = player.getLocation();
        double radiusSquared = radius * radius;
        long customizedSlots = 0;
        int examined = 0;
        for (org.bukkit.entity.Entity entity : player.getNearbyEntities(radius, radius, radius)) {
            if (examined++ >= MAX_PICKUP_ESTIMATE_ENTITIES) {
                break;
            }
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead() || item.getPickupDelay() > 0
                    || item.getLocation().distanceSquared(location) > radiusSquared) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            if (isPlainStack(stack)) {
                pickups.merge(stack.getType(), (long) stack.getAmount(), Long::sum);
            } else {
                customizedSlots += slotsFor(stack.getAmount(), Math.min(inventoryStackLimit, stack.getMaxStackSize()));
            }
        }

        if (pickups.isEmpty()) {
            return (int) Math.min(Integer.MAX_VALUE, customizedSlots);
        }

        Map<Material, Long> stored = new EnumMap<>(Material.class);
        countContentsByMaterial(contents).forEach((material, amount) -> {
            stored.put(material, amount.longValue());
            pickups.merge(material, amount.longValue(), Long::sum);
        });
        simulatePackedMaterialCounts(stored, rules, craftingState, excluded);
        simulatePackedMaterialCounts(pickups, rules, craftingState, excluded);
        long estimate = (long) estimatePackedSlotCount(pickups, inventoryStackLimit)
                - estimatePackedSlotCount(stored, inventoryStackLimit) + customizedSlots;
        return (int) Math.clamp(estimate, 0, Integer.MAX_VALUE);
    }

    private Map<Material, Integer> countContentsByMaterial(final ItemStack[] storage) {
        Map<Material, Integer> itemCounts = new EnumMap<>(Material.class);
        for (ItemStack item : storage) {
            if (item != null && !item.isEmpty() && isPlainStack(item)) {
                itemCounts.merge(item.getType(), item.getAmount(),
                        (existing, amount) -> existing + Math.min(amount, Integer.MAX_VALUE - existing));
            }
        }
        return itemCounts;
    }

    private static boolean isPlainStack(final ItemStack stack) {
        return matchesStack(stack, ItemStack.of(stack.getType()));
    }

    private static boolean matchesStack(final ItemStack stack, final ItemStack template) {
        return stack != null && !stack.isEmpty() && stack.isSimilar(template);
    }

    private void simulatePackedMaterialCounts(
            final Map<Material, Long> materialCounts,
            final List<PackRule> rules,
            final CraftingRequirementState craftingState,
            final Predicate<Material> excluded
    ) {
        if (materialCounts.isEmpty()) {
            return;
        }

        List<PackRule> orderedRules = new ArrayList<>();
        for (PackRule rule : rules) {
            if (!excluded.test(rule.input())
                    && isCraftingRequirementSatisfiedForRecipe(craftingState, rule.ratioIn())) {
                orderedRules.add(rule);
            }
        }

        Map<Material, Integer> depths = new EnumMap<>(Material.class);
        orderedRules.sort(Comparator.comparingInt(rule -> getPackDepth(rule.input(), rules, depths)));
        for (PackRule rule : orderedRules) {
            long available = materialCounts.getOrDefault(rule.input(), 0L);
            long crafts = available / rule.ratioIn();
            if (crafts > 0) {
                materialCounts.put(rule.input(), available % rule.ratioIn());
                materialCounts.merge(rule.output(), multiplyCount(crafts, rule.ratioOut()),
                        (existing, produced) -> existing + Math.min(produced, Long.MAX_VALUE - existing));
            }
        }
    }

    private int estimatePackedSlotCount(final Map<Material, Long> materialCounts, final int inventoryStackLimit) {
        long slots = 0;
        for (var entry : materialCounts.entrySet()) {
            slots += slotsFor(entry.getValue(), Math.min(inventoryStackLimit, entry.getKey().getMaxStackSize()));
            if (slots >= Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
        }
        return (int) slots;
    }

    private Set<Material> collectTrackableInputMaterials(
            final List<PackRule> rules,
            final Predicate<Material> excluded
    ) {
        Set<Material> trackableInputs = new HashSet<>();
        for (PackRule rule : rules) {
            if (!excluded.test(rule.input())) {
                trackableInputs.add(rule.input());
            }
        }

        return trackableInputs;
    }

    private static long countMatchingItems(final ItemStack[] contents, final ItemStack template) {
        long amount = 0;
        for (ItemStack stack : contents) {
            if (matchesStack(stack, template)) {
                amount += stack.getAmount();
            }
        }
        return amount;
    }

    private static ItemStack[] cloneContents(final ItemStack[] original) {
        ItemStack[] copy = new ItemStack[original.length];
        for (int i = 0; i < original.length; i++) {
            copy[i] = original[i] == null ? null : original[i].clone();
        }
        return copy;
    }

    private boolean storageContentsMatch(final ItemStack[] expected, final ItemStack[] actual) {
        if (expected.length != actual.length) {
            return false;
        }

        for (int i = 0; i < expected.length; i++) {
            if (!Objects.equals(expected[i], actual[i])) {
                return false;
            }
        }

        return true;
    }

    private static void removeFromContents(final ItemStack[] contents, final ItemStack template, int amount) {
        for (int i = 0; i < contents.length && amount > 0; i++) {
            ItemStack stack = contents[i];
            if (!matchesStack(stack, template)) {
                continue;
            }

            int stackAmount = stack.getAmount();
            if (stackAmount <= amount) {
                amount -= stackAmount;
                contents[i] = null;
            } else {
                stack.setAmount(stackAmount - amount);
                amount = 0;
            }
        }
    }

    private static int outputStackSpace(final ItemStack stack, final int maxStackSize) {
        return Math.max(0, Math.min(maxStackSize, stack.getMaxStackSize()) - stack.getAmount());
    }

    private static void addToContents(
            final ItemStack[] contents, final ItemStack template, int remaining, final int maxStackSize
    ) {
        for (ItemStack stack : contents) {
            if (remaining == 0) {
                break;
            }
            if (matchesStack(stack, template)) {
                int moved = Math.min(outputStackSpace(stack, maxStackSize), remaining);
                if (moved > 0) {
                    stack.setAmount(stack.getAmount() + moved);
                    remaining -= moved;
                }
            }
        }

        for (int i = 0; i < contents.length && remaining > 0; i++) {
            if (contents[i] == null || contents[i].isEmpty()) {
                int moved = Math.min(maxStackSize, remaining);
                contents[i] = ItemStack.of(template.getType(), moved);
                remaining -= moved;
            }
        }
    }

    private void openExcludeMenu(final Player player, final int page) {
        List<Material> configuredInputs = getConfiguredInputMaterials();
        if (configuredInputs.isEmpty()) {
            player.sendMessage(Component.text("No pack inputs are currently configured.", NamedTextColor.YELLOW));
            return;
        }

        UUID playerId = player.getUniqueId();
        ExcludeMenuHolder previous = excludeMenuSessions.get(playerId);
        ExcludeMenuHolder holder = new ExcludeMenuHolder(playerId, isBedrockPlayer.test(playerId), configuredInputs);
        Inventory inventory = Bukkit.createInventory(
                holder,
                EXCLUDE_MENU_SIZE,
                Component.text("SmartPack Exclusions", NamedTextColor.DARK_GREEN)
        );
        holder.inventory = inventory;
        holder.session = new ExcludeMenuSession(plugin, playerId);
        renderExcludeMenu(holder, page);
        if (player.openInventory(inventory) == null) {
            return;
        }
        if (previous != null) {
            // Paper normally closes the previous view during openInventory.
            finishExcludeMenu(player, previous, true);
            holder.session = new ExcludeMenuSession(plugin, playerId);
            renderExcludeMenu(holder, page);
        }
        excludeMenuSessions.put(playerId, holder);
    }

    private void handleExcludeMenuClick(final InventoryClickEvent event, final ExcludeMenuHolder holder) {
        event.setCancelled(true);

        if (!(event.getWhoClicked() instanceof Player player)
                || excludeMenuSessions.get(player.getUniqueId()) != holder) {
            return;
        }

        int rawSlot = event.getRawSlot();
        if (rawSlot < 0 || rawSlot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        if (!event.getClick().isLeftClick() && !event.getClick().isRightClick()) {
            return;
        }

        int totalPages = getExcludeMenuPageCount(holder.inputs.size());

        if (rawSlot == EXCLUDE_MENU_MODE_SLOT) {
            if (holder.bedrock) {
                holder.persistentEditMode = !holder.persistentEditMode;
                renderExcludeMenu(holder, holder.page);
            }
            return;
        }

        if (rawSlot < EXCLUDE_MENU_CONTENT_SIZE) {
            int materialIndex = holder.page * EXCLUDE_MENU_CONTENT_SIZE + rawSlot;
            if (materialIndex >= holder.inputs.size()) {
                return;
            }

            Material material = holder.inputs.get(materialIndex);
            ExcludeMenuSession session = holder.session;
            // Geyser cannot reliably distinguish left/right inventory clicks.
            // The mode button makes both actions available through ordinary clicks.
            if (holder.bedrock ? holder.persistentEditMode : event.getClick().isRightClick()) {
                toggleDraftExclusion(session.persistent, material);
                session.nextRun.remove(material);
            } else if (!session.persistent.contains(material)) {
                toggleDraftExclusion(session.nextRun, material);
            } else {
                return;
            }

            holder.inventory.setItem(rawSlot, createExcludeMenuItem(material, holder));
            return;
        }

        if (rawSlot == EXCLUDE_MENU_CANCEL_SLOT || rawSlot == EXCLUDE_MENU_APPLY_SLOT) {
            finishExcludeMenu(player, holder, rawSlot == EXCLUDE_MENU_APPLY_SLOT);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.getOpenInventory().getTopInventory().getHolder() == holder) {
                    player.closeInventory();
                }
            });
            return;
        }

        if (rawSlot == EXCLUDE_MENU_PREVIOUS_SLOT && holder.page > 0) {
            renderExcludeMenu(holder, holder.page - 1);
        } else if (rawSlot == EXCLUDE_MENU_NEXT_SLOT && holder.page + 1 < totalPages) {
            renderExcludeMenu(holder, holder.page + 1);
        }
    }

    private void finishExcludeMenu(final Player player, final ExcludeMenuHolder holder, final boolean apply) {
        if (!holder.playerId.equals(player.getUniqueId()) || !excludeMenuSessions.remove(holder.playerId, holder)) {
            return;
        }
        if (apply) {
            applyExcludeMenuChanges(player, holder.session);
        } else {
            player.sendMessage(Component.text("Exclusion changes canceled.", NamedTextColor.YELLOW));
        }
    }

    private static void toggleDraftExclusion(final Set<Material> exclusions, final Material material) {
        if (!exclusions.remove(material)) {
            exclusions.add(material);
        }
    }

    private void fillExcludeMenuControls(
            final Inventory inventory,
            final int page,
            final int totalPages,
            final ExcludeMenuHolder holder
    ) {
        if (!holder.bedrock) {
            for (int slot = EXCLUDE_MENU_CONTENT_SIZE; slot < EXCLUDE_MENU_SIZE; slot++) {
                inventory.setItem(slot, createMenuFillerItem());
            }
        }

        inventory.setItem(EXCLUDE_MENU_INFO_SLOT, createExcludeMenuInfoItem(page, totalPages, holder));
        if (holder.bedrock) {
            boolean persistentEditMode = holder.persistentEditMode;
            inventory.setItem(
                EXCLUDE_MENU_MODE_SLOT,
                createMenuControlItem(
                        persistentEditMode ? Material.REDSTONE_TORCH : Material.CLOCK,
                        "Edit Mode: " + (persistentEditMode ? "Permanent" : "Next Run Only"),
                        persistentEditMode ? NamedTextColor.RED : NamedTextColor.YELLOW,
                        List.of(
                                Component.text("Select items to toggle " + (persistentEditMode ? "permanent exclusions." : "one-time skips."), NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text("Click to switch to " + (persistentEditMode ? "Next Run Only." : "Permanent."), NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false)
                        )
                )
            );
        }

        if (page > 0) {
            inventory.setItem(
                    EXCLUDE_MENU_PREVIOUS_SLOT,
                    createMenuControlItem(Material.ARROW, "Previous Page", NamedTextColor.YELLOW)
            );
        }

        if (page + 1 < totalPages) {
            inventory.setItem(
                    EXCLUDE_MENU_NEXT_SLOT,
                    createMenuControlItem(Material.ARROW, "Next Page", NamedTextColor.YELLOW)
            );
        }

        inventory.setItem(
                EXCLUDE_MENU_APPLY_SLOT,
                createMenuControlItem(
                        Material.LIME_DYE,
                        "Apply Changes",
                        NamedTextColor.GREEN,
                        List.of(
                                Component.text("Keep the current exclusions and close this menu.", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false)
                        )
                )
        );

        inventory.setItem(
                EXCLUDE_MENU_CANCEL_SLOT,
                createMenuControlItem(
                        Material.BARRIER,
                        "Cancel Changes",
                        NamedTextColor.RED,
                        List.of(
                                Component.text("Undo all edits from this menu and close it.", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false)
                        )
                )
        );
    }

    private ItemStack createExcludeMenuItem(
            final Material material,
            final ExcludeMenuHolder holder
    ) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();

        boolean persistentExcluded = holder.session.persistent.contains(material);
        boolean nextRunExcluded = holder.session.nextRun.contains(material);
        Component statusPrefix = persistentExcluded
                ? Component.text("X ", NamedTextColor.RED)
                : nextRunExcluded
                ? Component.text("! ", NamedTextColor.YELLOW)
                : Component.text("OK ", NamedTextColor.GREEN);
        Component materialName = Component.text(
                getItemName(material),
                persistentExcluded ? NamedTextColor.GRAY : nextRunExcluded ? NamedTextColor.YELLOW : NamedTextColor.WHITE
        );

        meta.setEnchantmentGlintOverride(persistentExcluded || nextRunExcluded);
        meta.displayName(statusPrefix.append(materialName).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        if (persistentExcluded) {
            lore.addAll(List.of(
                    Component.text("Persistent exclusion is active.", NamedTextColor.RED)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("This slot glows to show an active exclusion.", NamedTextColor.DARK_RED)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text(holder.bedrock
                            ? holder.persistentEditMode ? "Click to include this item again."
                            : "Select Permanent mode to include this item again."
                            : "Right-click to include this item again.", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)
            ));
            if (!holder.bedrock) {
                lore.add(Component.text("Left-click is unavailable while persistent exclusion is active.", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false));
            }
        } else if (nextRunExcluded) {
            lore.addAll(List.of(
                    Component.text("This item will be skipped on the next pack run only.", NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("The slot glow marks a temporary exclusion.", NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text(holder.bedrock
                            ? holder.persistentEditMode ? "Click to make the exclusion permanent."
                            : "Click to remove the one-time skip."
                            : "Left-click to remove the one-time skip.", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)
            ));
            if (!holder.bedrock) {
                lore.add(Component.text("Right-click to make the exclusion persistent.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
            }
        } else {
            lore.addAll(List.of(
                    Component.text("No exclusion is active.", NamedTextColor.GREEN)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text(holder.bedrock
                            ? holder.persistentEditMode ? "Click to exclude it permanently."
                            : "Click to skip it on the next run only."
                            : "Left-click to skip it on the next run only.", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)
            ));
            if (!holder.bedrock) {
                lore.add(Component.text("Right-click to exclude it persistently.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
            }
        }

        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createExcludeMenuInfoItem(final int page, final int totalPages, final ExcludeMenuHolder holder) {
        ItemStack item = new ItemStack(Material.BOOK);
        ItemMeta meta = item.getItemMeta();

        meta.displayName(
                Component.text("Exclusion Help", NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false)
        );
        List<Component> lore = new ArrayList<>();
        if (holder.bedrock) {
            lore.add(Component.text("Edit mode: " + (holder.persistentEditMode ? "Permanent" : "Next Run Only"), NamedTextColor.YELLOW)
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("Click the mode button to switch, then select items.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
        } else {
            lore.add(Component.text("Left-click: skip on the next pack run only.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("Right-click: toggle a persistent exclusion.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
        }
        lore.addAll(List.of(
                Component.text("Glowing slots show selected exclusions.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Red X = persistent, yellow ! = next run only.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Closing the menu or using green applies; red X cancels.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Use the red X button to cancel all edits from this menu.", NamedTextColor.RED)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Page " + (page + 1) + " of " + totalPages, NamedTextColor.YELLOW)
                        .decoration(TextDecoration.ITALIC, false)
        ));

        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createMenuControlItem(
            final Material material,
            final String name,
            final NamedTextColor color
    ) {
        return createMenuControlItem(material, name, color, Collections.emptyList());
    }

    private ItemStack createMenuControlItem(
            final Material material,
            final String name,
            final NamedTextColor color,
            final List<Component> lore
    ) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();

        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        if (!lore.isEmpty()) {
            meta.lore(lore);
        }
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createMenuFillerItem() {
        ItemStack item = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = item.getItemMeta();

        meta.displayName(Component.text(" ", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    private List<Material> getConfiguredInputMaterials() {
        List<PackRule> rules = plugin.getEffectivePackRules();

        List<Material> configuredInputs = new ArrayList<>();
        for (PackRule rule : rules) {
            configuredInputs.add(rule.input());
        }
        configuredInputs.sort(Comparator.comparing(this::getItemName));
        return configuredInputs;
    }

    private int getExcludeMenuPageCount(final int materialCount) {
        return Math.max(1, (int) Math.ceil((double) materialCount / EXCLUDE_MENU_CONTENT_SIZE));
    }

    private void renderExcludeMenu(final ExcludeMenuHolder holder, final int requestedPage) {
        List<Material> inputs = holder.inputs;
        int totalPages = getExcludeMenuPageCount(inputs.size());
        int page = Math.clamp(requestedPage, 0, totalPages - 1);
        Inventory inventory = holder.inventory;
        inventory.clear();
        holder.page = page;

        int startIndex = page * EXCLUDE_MENU_CONTENT_SIZE;
        for (int slot = 0; slot < EXCLUDE_MENU_CONTENT_SIZE; slot++) {
            int materialIndex = startIndex + slot;
            if (materialIndex >= inputs.size()) {
                break;
            }

            inventory.setItem(slot, createExcludeMenuItem(inputs.get(materialIndex), holder));
        }

        fillExcludeMenuControls(inventory, page, totalPages, holder);
    }

    private String getMessage(final String path, final String fallback) {
        String value = plugin.getConfig().getString(path);
        return sanitizeMessage(value == null ? fallback : value);
    }

    private String sanitizeMessage(final String message) {
        return message
                .replace("\u00C3\u201A\u00C2\u00A7", "\u00A7")
                .replace("\u00C2\u00A7", "\u00A7");
    }

    private String normalizeDisplayArrows(final String message) {
        return message.replace(" -> ", " → ");
    }

    private String getItemName(final Material material) {
        Component rendered = GlobalTranslator.render(Component.translatable(material), Locale.US);
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);

        if (plain == null || plain.isBlank()) {
            return prettifyMaterialName(material);
        }

        return plain;
    }

    private String prettifyMaterialName(final Material material) {
        String raw = material.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        String[] parts = raw.split(" ");
        StringBuilder builder = new StringBuilder();

        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }

            if (!builder.isEmpty()) {
                builder.append(' ');
            }

            builder.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                builder.append(part.substring(1));
            }
        }

        return builder.toString();
    }

    private String formatItemAmount(final long amount, final Material material) {
        return amount + " " + getItemName(material);
    }

    private String formatMaterialTotals(final Map<Material, Integer> materialTotals) {
        List<Map.Entry<Material, Integer>> entries = new ArrayList<>(materialTotals.entrySet());
        entries.removeIf(entry -> entry.getValue() <= 0);

        if (entries.isEmpty()) {
            return "nothing";
        }

        entries.sort(Comparator
                .<Map.Entry<Material, Integer>>comparingInt(entry -> getPackDepth(entry.getKey()))
                .reversed()
                .thenComparing(entry -> getItemName(entry.getKey())));

        StringJoiner joiner = new StringJoiner(" + ");
        for (Map.Entry<Material, Integer> entry : entries) {
            joiner.add(formatItemAmount(entry.getValue(), entry.getKey()));
        }

        return joiner.toString();
    }

    private int getPackDepth(final Material material) {
        return getPackDepth(material, plugin.getEffectivePackRules(), new EnumMap<>(Material.class));
    }

    private int getPackDepth(
            final Material material, final List<PackRule> rules, final Map<Material, Integer> depths
    ) {
        Integer cached = depths.get(material);
        if (cached != null) {
            return cached;
        }

        int depth = 0;
        for (PackRule rule : rules) {
            if (rule.output() == material) {
                depth = Math.max(depth, getPackDepth(rule.input(), rules, depths) + 1);
            }
        }

        depths.put(material, depth);
        return depth;
    }

    private String formatPackResult(
            final long producedAmount,
            final Material producedMaterial,
            final long leftoverAmount,
            final Material leftoverMaterial
    ) {
        String result = formatItemAmount(producedAmount, producedMaterial);

        if (leftoverAmount > 0) {
            result += " + " + formatItemAmount(leftoverAmount, leftoverMaterial);
        }

        return result;
    }

    private record PackRequest(
            boolean automatic,
            InventoryView chestView,
            Block chestBlock,
            boolean fromCommand
    ) {

        private static PackRequest command() {
            return new PackRequest(false, null, null, true);
        }

        private static PackRequest manual() {
            return new PackRequest(false, null, null, false);
        }

        private static PackRequest auto() {
            return new PackRequest(true, null, null, false);
        }

        private static PackRequest openedChest(final InventoryView view, final Block block, final boolean fromCommand) {
            return new PackRequest(false, view, block, fromCommand);
        }

        private boolean chestTarget() {
            return chestView != null;
        }

        private boolean includeNearbyPickups() {
            return !chestTarget();
        }

        private boolean settleInventory() {
            return !chestTarget();
        }

        private Inventory targetInventory(final Player player) {
            return chestTarget() ? chestView.getTopInventory() : player.getInventory();
        }
    }

    private record RunningPack(Player player, PackRequest request, PackExecution execution, PendingAutoPack auto) {}

    private static final class PendingAutoPack {
        private final Player player;
        private final Set<AutoPackTrigger> triggers;
        private boolean ready;
        private boolean waitedForPack;
        private boolean waitedForCooldown;

        private PendingAutoPack(final Player player, final AutoPackTrigger trigger) {
            this.player = player;
            this.triggers = EnumSet.of(trigger);
        }
    }

    private enum AutoPackTrigger {
        PICKUP("pickup", true),
        JOIN("join", false),
        CRAFTING_TABLE_PLACE("crafting_table_place", true),
        CRAFTING_TABLE_NEARBY("crafting_table_nearby", true);

        private final String configKey;
        private final boolean defaultEnabled;

        AutoPackTrigger(final String configKey, final boolean defaultEnabled) {
            this.configKey = configKey;
            this.defaultEnabled = defaultEnabled;
        }

        private String configKey() {
            return configKey;
        }

        private boolean defaultEnabled() {
            return defaultEnabled;
        }
    }

    private record PackingPlan(
            long availableInput, long inputConsumed, long outputProduced, int additionalSlotsNeeded, ItemStack[] packedContents
    ) {
    }

    private record AttemptResult(int produced, int inputConsumed, boolean inventoryChanged) {
    }

    private record PassResult(
            boolean hadValidAttempt,
            boolean madeAnyChange,
            boolean blockedByCraftingRequirement,
            boolean usedSmallRecipeBypass,
            boolean inventoryChangedDuringPass
    ) {
    }

    private record InventoryFailure(
            long availableInput, Material inputMaterial, long producedAmount, Material producedMaterial, long leftoverInput
    ) {
    }

    private record SkippedMaterial(int amount, Material material) {
    }

    private record FailureSummary(int slotsToUnblock, int nearbyPickupSlots, Map<Material, InventoryFailure> failures) {
    }

    private record PackResult(
            boolean packedItems,
            boolean hadValidAttempt,
            boolean blockedByCraftingRequirement,
            boolean usedSmallRecipeBypass,
            boolean inventoryChangedDuringRun,
            int slotsToUnblock,
            int nearbyPickupSlots,
            Map<Material, InventoryFailure> inventoryFailures,
            List<SkippedMaterial> skippedMaterials
    ) {
    }

    private record OriginSummary(
            int initialInputAmount,
            Map<Material, Integer> finalMaterialTotals
    ) {
        private int totalFinalItems() {
            int total = 0;
            for (int amount : finalMaterialTotals.values()) {
                total += amount;
            }
            return total;
        }
    }

    private record OutputAllocation(Material originMaterial, long remainder, int consumedInput) {
    }

    private record CraftingTableContainers(boolean bundles, boolean shulkerBoxes) {
    }

    private enum CraftingTableLocation {
        ELIGIBLE,
        INELIGIBLE_BUNDLE,
        INELIGIBLE_SHULKER_BOX
    }

    private record CraftingRequirementState(
            boolean valid,
            String failureMessage,
            CraftingTableMode mode,
            int range,
            boolean hasInventoryTable,
            boolean hasNearbyTable,
            boolean bypassForSmallRecipes,
            int bypassMaxRatioIn
    ) {
        private boolean qualifiesForSmallRecipeBypass(final int ratioIn) {
            return bypassForSmallRecipes && ratioIn <= bypassMaxRatioIn;
        }
    }

    private static final class ExcludeMenuSession {
        private final Set<Material> initialPersistent;
        private final Set<Material> initialNextRun;
        private final Set<Material> persistent;
        private final Set<Material> nextRun;

        private ExcludeMenuSession(final SmartPack plugin, final UUID playerId) {
            initialPersistent = plugin.getPackInputExcludedPersistentSnapshot(playerId);
            initialNextRun = plugin.getPackInputExcludedNextRunSnapshot(playerId);
            persistent = new HashSet<>(initialPersistent);
            nextRun = new HashSet<>(initialNextRun);
        }
    }

    private static final class PackExecution {
        private PackedBlocks nexus;

        private Set<Material> nextRunExclusions;
        private boolean hadValidAttempt;
        private boolean blockedByCraftingRequirement;
        private boolean usedSmallRecipeBypass;
        private boolean packedRecipeWithoutSmallRecipeBypass;
        private int settleTicksRemaining;
        private final Map<Material, Integer> initialInputTotals = new LinkedHashMap<>();
        private final Map<Material, LinkedHashMap<Material, Integer>> trackedMaterialOrigins = new EnumMap<>(Material.class);
        private final Set<Material> convertedOrigins = new HashSet<>();

        private void merge(final PackResult result) {
            hadValidAttempt |= result.hadValidAttempt();
            blockedByCraftingRequirement |= result.blockedByCraftingRequirement();
            usedSmallRecipeBypass |= result.usedSmallRecipeBypass();
        }

        private boolean hasSuccessfulConversions() {
            return !convertedOrigins.isEmpty();
        }

        private void syncTrackedInventory(
                final Map<Material, Integer> liveCounts,
                final Set<Material> trackableInputMaterials
        ) {
            for (Map.Entry<Material, Integer> entry : liveCounts.entrySet()) {
                Material material = entry.getKey();
                int liveAmount = entry.getValue();
                int trackedAmount = getTrackedAmount(material);

                if (liveAmount < trackedAmount) {
                    removeTrackedAmount(material, trackedAmount - liveAmount);
                    continue;
                }

                if (liveAmount > trackedAmount && trackableInputMaterials.contains(material)) {
                    trackNewInput(material, liveAmount - trackedAmount);
                }
            }

            for (Material material : new ArrayList<>(trackedMaterialOrigins.keySet())) {
                if (liveCounts.containsKey(material)) {
                    continue;
                }

                removeTrackedAmount(material, getTrackedAmount(material));
            }
        }

        private void recordSuccessfulConversion(
                final Material input,
                final Material output,
                final int ratioIn,
                final int ratioOut,
                final int consumedInput,
                final int producedOutput
        ) {
            Map<Material, Integer> consumedByOrigin = consumeTrackedAmounts(input, consumedInput);
            if (consumedByOrigin.isEmpty()) {
                return;
            }

            convertedOrigins.addAll(consumedByOrigin.keySet());

            Map<Material, Integer> producedByOrigin = allocateProducedAmounts(
                    consumedByOrigin,
                    ratioIn,
                    ratioOut,
                    producedOutput
            );
            for (Map.Entry<Material, Integer> entry : producedByOrigin.entrySet()) {
                if (entry.getValue() <= 0) {
                    continue;
                }

                addTrackedAmount(output, entry.getKey(), entry.getValue());
            }
        }

        private Map<Material, OriginSummary> buildOriginSummaries() {
            Map<Material, OriginSummary> summaries = new LinkedHashMap<>();

            for (Map.Entry<Material, Integer> entry : initialInputTotals.entrySet()) {
                Material origin = entry.getKey();
                if (!convertedOrigins.contains(origin)) {
                    continue;
                }

                Map<Material, Integer> finalTotals = new EnumMap<>(Material.class);
                for (Map.Entry<Material, LinkedHashMap<Material, Integer>> materialEntry : trackedMaterialOrigins.entrySet()) {
                    int amount = materialEntry.getValue().getOrDefault(origin, 0);
                    if (amount > 0) {
                        finalTotals.put(materialEntry.getKey(), amount);
                    }
                }

                if (!finalTotals.isEmpty()) {
                    summaries.put(origin, new OriginSummary(entry.getValue(), finalTotals));
                }
            }

            return summaries;
        }

        private Map<Material, Integer> consumeTrackedAmounts(final Material material, final int amount) {
            if (amount <= 0) {
                return Collections.emptyMap();
            }

            int trackedAmount = getTrackedAmount(material);
            if (trackedAmount < amount) {
                trackNewInput(material, amount - trackedAmount);
            }

            LinkedHashMap<Material, Integer> origins = trackedMaterialOrigins.get(material);
            if (origins == null || origins.isEmpty()) {
                return Collections.emptyMap();
            }

            int remaining = amount;
            Map<Material, Integer> consumedByOrigin = new LinkedHashMap<>();
            List<Material> emptiedOrigins = new ArrayList<>();

            for (Map.Entry<Material, Integer> entry : origins.entrySet()) {
                if (remaining <= 0) {
                    break;
                }

                int taken = Math.min(entry.getValue(), remaining);
                if (taken <= 0) {
                    continue;
                }

                consumedByOrigin.put(entry.getKey(), taken);

                int updatedAmount = entry.getValue() - taken;
                if (updatedAmount > 0) {
                    entry.setValue(updatedAmount);
                } else {
                    emptiedOrigins.add(entry.getKey());
                }

                remaining -= taken;
            }

            for (Material emptiedOrigin : emptiedOrigins) {
                origins.remove(emptiedOrigin);
            }

            if (origins.isEmpty()) {
                trackedMaterialOrigins.remove(material);
            }

            return consumedByOrigin;
        }

        private Map<Material, Integer> allocateProducedAmounts(
                final Map<Material, Integer> consumedByOrigin,
                final int ratioIn,
                final int ratioOut,
                final int producedOutput
        ) {
            if (consumedByOrigin.isEmpty() || producedOutput <= 0 || ratioIn <= 0 || ratioOut <= 0) {
                return Collections.emptyMap();
            }

            int totalConsumed = 0;
            for (int amount : consumedByOrigin.values()) {
                totalConsumed += amount;
            }
            if (totalConsumed <= 0) {
                return Collections.emptyMap();
            }

            Map<Material, Integer> producedByOrigin = new LinkedHashMap<>();
            List<OutputAllocation> allocations = new ArrayList<>();
            int assignedOutput = 0;

            for (Map.Entry<Material, Integer> entry : consumedByOrigin.entrySet()) {
                long scaledOutput = (long) entry.getValue() * producedOutput;
                int baseOutput = (int) (scaledOutput / totalConsumed);
                long remainder = scaledOutput % totalConsumed;

                producedByOrigin.put(entry.getKey(), baseOutput);
                assignedOutput += baseOutput;
                allocations.add(new OutputAllocation(entry.getKey(), remainder, entry.getValue()));
            }

            allocations.sort(
                    Comparator.comparingLong(OutputAllocation::remainder)
                            .reversed()
                            .thenComparing(Comparator.comparingInt(OutputAllocation::consumedInput).reversed())
            );

            int remainingOutput = producedOutput - assignedOutput;
            while (remainingOutput > 0 && !allocations.isEmpty()) {
                for (OutputAllocation allocation : allocations) {
                    producedByOrigin.merge(allocation.originMaterial(), 1, Integer::sum);
                    remainingOutput--;
                    if (remainingOutput == 0) {
                        break;
                    }
                }
            }

            return producedByOrigin;
        }

        private void trackNewInput(final Material material, final int amount) {
            if (amount <= 0) {
                return;
            }

            addTrackedAmount(material, material, amount);
            initialInputTotals.merge(material, amount, Integer::sum);
        }

        private void addTrackedAmount(final Material material, final Material origin, final int amount) {
            if (amount <= 0) {
                return;
            }

            trackedMaterialOrigins
                    .computeIfAbsent(material, ignored -> new LinkedHashMap<>())
                    .merge(origin, amount, Integer::sum);
        }

        private int getTrackedAmount(final Material material) {
            Map<Material, Integer> origins = trackedMaterialOrigins.get(material);
            if (origins == null) {
                return 0;
            }

            int total = 0;
            for (int amount : origins.values()) {
                total += amount;
            }
            return total;
        }

        private void removeTrackedAmount(final Material material, final int amount) {
            if (amount <= 0) {
                return;
            }

            LinkedHashMap<Material, Integer> origins = trackedMaterialOrigins.get(material);
            if (origins == null || origins.isEmpty()) {
                return;
            }

            int remaining = drainOriginAmount(origins, material, amount);
            if (remaining > 0) {
                for (Material origin : new ArrayList<>(origins.keySet())) {
                    if (origin == material) {
                        continue;
                    }

                    remaining = drainOriginAmount(origins, origin, remaining);
                    if (remaining <= 0) {
                        break;
                    }
                }
            }

            if (origins.isEmpty()) {
                trackedMaterialOrigins.remove(material);
            }
        }

        private int drainOriginAmount(
                final LinkedHashMap<Material, Integer> origins,
                final Material origin,
                final int amount
        ) {
            int existing = origins.getOrDefault(origin, 0);
            if (existing <= 0 || amount <= 0) {
                return amount;
            }

            int removed = Math.min(existing, amount);
            int updatedAmount = existing - removed;
            if (updatedAmount > 0) {
                origins.put(origin, updatedAmount);
            } else {
                origins.remove(origin);
            }

            return amount - removed;
        }

        private void resetSettleTicks() {
            settleTicksRemaining = PACK_SETTLE_TICKS;
        }

        private boolean shouldWaitForInventoryToSettle() {
            return settleTicksRemaining > 0;
        }

        private void consumeSettleTick() {
            settleTicksRemaining--;
        }
    }

    private record SmartPackerForm(String content, List<Integer> actions, List<BedrockForms.Button> buttons,
                                   boolean autoEnabled) { }

    private static final class SmartPackerMenuHolder implements InventoryHolder {
        private final UUID playerId;
        private Inventory inventory;
        private boolean actionPending;

        private SmartPackerMenuHolder(final UUID playerId) {
            this.playerId = playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class ExcludeMenuHolder implements InventoryHolder {

        private final UUID playerId;
        private final boolean bedrock;
        private final List<Material> inputs;
        private ExcludeMenuSession session;
        private int page;
        private boolean persistentEditMode;
        private Inventory inventory;

        private ExcludeMenuHolder(final UUID playerId, final boolean bedrock, final List<Material> inputs) {
            this.playerId = playerId;
            this.bedrock = bedrock;
            this.inputs = List.copyOf(inputs);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }

    }
}

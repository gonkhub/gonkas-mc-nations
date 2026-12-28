package com.gonk.omnifix.support;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.neoforged.neoforge.items.SlotItemHandler;
import net.neoforged.neoforge.items.wrapper.CombinedInvWrapper;
import net.neoforged.neoforge.items.wrapper.RangedWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Passes on to CervLogger the changes it cannot see by itself (gonkhub/gonkas-mc-nations#109).
 *
 * CervLogger 1.1.0 is the server's block log. It learns about blocks from NeoForge's events and from
 * the vanilla break, and about items from slots that sit directly on a block's {@code Container}. That
 * leaves out Effortless Building, which sets and removes blocks straight on the level; every menu built
 * on item handlers, MineColonies' racks above all; and Quark's transfer buttons, which move items
 * without a slot click.
 *
 * CervLogger is on the server only and is not a build dependency, so it is reached by reflection.
 * Without it, or if an update moves what is looked up here, all of this does nothing.
 *
 * <h2>Item handler slots</h2>
 *
 * A handler does not know its block. The menu does: it holds the block entity in a field, and the
 * block entity holds the handler in one of its own. A row's slot number is
 * {@code 1000 * (1 + which handler field) + slot in that handler}, so it can never be taken for one of
 * CervLogger's own, and a rollback finds its way back to the same slot.
 */
public final class BlockLog {
   private static final Logger LOGGER = LoggerFactory.getLogger(BlockLog.class);
   private static final int HANDLER_STRIDE = 1000;
   /** The handler belongs to the block but is not one of its fields: logged, never rolled back. */
   private static final int UNKNOWN_HANDLER = 900;

   /** Object as well: Create's menus keep their block in a generic field. */
   private static final ClassValue<List<Field>> BLOCK_FIELDS = fieldsOf(type -> type == Object.class
         || type == ContainerLevelAccess.class || BlockEntity.class.isAssignableFrom(type));
   private static final ClassValue<List<Field>> HANDLER_FIELDS = fieldsOf(IItemHandler.class::isAssignableFrom);

   private static Api api;
   private static boolean looked;
   private static boolean complained;

   private BlockLog() {
   }

   /** One block as it was before something changed it. */
   public record Before(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState state, CompoundTag data) {
   }

   /** One item handler slot as it was before a click. */
   public record SlotBefore(BlockEntity block, IItemHandler handler, int slot, int loggedSlot, ItemStack stack) {
   }

   // ---- blocks ----------------------------------------------------------------------------

   /** Null when nothing should be logged. */
   public static Before beforeBlock(Object player, Object level, BlockPos pos) {
      if (!(player instanceof ServerPlayer serverPlayer) || !(level instanceof ServerLevel serverLevel)) {
         return null;
      }
      final Api log = api();
      if (log == null || !log.on(log.logBlocks) || !serverLevel.isLoaded(pos)) {
         return null;
      }
      return new Before(serverPlayer, serverLevel, pos.immutable(), serverLevel.getBlockState(pos), data(serverLevel, pos));
   }

   public static void afterBlock(Before before) {
      final Api log = api();
      if (before == null || log == null) {
         return;
      }
      final BlockState now = before.level.getBlockState(before.pos);
      if (now == before.state) {
         return;
      }
      final boolean broken = now.isAir();
      final String was = BlockStateParser.serialize(before.state);
      final String is = BlockStateParser.serialize(now);
      log.call(log.logBlock, before.player.getScoreboardName(), before.level, before.pos, broken ? 0 : 1,
            broken ? was : is, broken ? is : was, before.data, data(before.level, before.pos));
   }

   private static CompoundTag data(ServerLevel level, BlockPos pos) {
      final BlockEntity block = level.getBlockEntity(pos);
      return block == null ? null : block.saveWithFullMetadata(level.registryAccess());
   }

   // ---- items -----------------------------------------------------------------------------

   /** The menu's item handler slots, or an empty list when there is nothing to log. */
   public static List<SlotBefore> beforeSlots(AbstractContainerMenu menu, ServerPlayer player) {
      final Api log = api();
      if (log == null || !log.on(log.logContainers)) {
         return List.of();
      }
      List<BlockEntity> blocks = null;
      final List<SlotBefore> out = new ArrayList<>();
      for (final Slot slot : menu.slots) {
         if (!(slot instanceof SlotItemHandler handlerSlot)) {
            continue;
         }
         if (blocks == null) {
            blocks = blocksOf(menu, player.serverLevel());
            if (blocks.isEmpty()) {
               return List.of();
            }
         }
         final SlotBefore before = resolve(blocks, handlerSlot.getItemHandler(), handlerSlot.getSlotIndex());
         if (before != null) {
            out.add(before);
         }
      }
      return out;
   }

   public static void afterSlots(ServerPlayer player, List<SlotBefore> slots) {
      final Api log = api();
      if (log == null) {
         return;
      }
      for (final SlotBefore slot : slots) {
         if (slot.slot >= slot.handler.getSlots()) {
            continue;
         }
         final ItemStack was = slot.stack;
         final ItemStack is = slot.handler.getStackInSlot(slot.slot);
         if (ItemStack.matches(was, is)) {
            continue;
         }
         final ServerLevel level = player.serverLevel();
         final Object wasData = log.call(log.encodeStack, level, was);
         final Object isData = log.call(log.encodeStack, level, is);
         if (wasData == null || isData == null) {
            continue;
         }
         if (!was.isEmpty() && !is.isEmpty() && !ItemStack.isSameItemSameComponents(was, is)) {
            logItems(log, player, level, slot, 0, was, was.getCount(), wasData, "");
            logItems(log, player, level, slot, 1, is, is.getCount(), "", isData);
         } else {
            final int delta = is.getCount() - was.getCount();
            logItems(log, player, level, slot, delta > 0 ? 1 : 0, delta > 0 ? is : was, Math.abs(delta), wasData, isData);
         }
      }
   }

   private static void logItems(Api log, ServerPlayer player, ServerLevel level, SlotBefore slot, int action,
         ItemStack stack, int amount, Object was, Object is) {
      log.call(log.logContainer, player.getScoreboardName(), level, slot.block.getBlockPos(), action,
            BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), amount, slot.loggedSlot, blockId(slot.block), was, is);
   }

   /** What CervLogger itself would record for a click, for moves that are not clicks. */
   public static Object beforeOwnSlots(AbstractContainerMenu menu, ServerPlayer player) {
      final Api log = api();
      return log == null ? null : log.call(log.capture, menu, player);
   }

   public static void afterOwnSlots(ServerPlayer player, Object captured) {
      final Api log = api();
      if (log != null && captured != null) {
         log.call(log.record, player, captured);
      }
   }

   // ---- rollback --------------------------------------------------------------------------

   /** Null when the row is one of CervLogger's own; otherwise whether the slot was put back. */
   public static Boolean rollBackSlot(MinecraftServer server, Object row, boolean restore) {
      final Api log = api();
      final Object snapshot = log == null ? null : read(row, "snapshot");
      if (snapshot == null) {
         return null;
      }
      final int logged = (int) read(snapshot, "slot");
      if (logged < HANDLER_STRIDE) {
         return null;
      }
      final Object beforeData = read(snapshot, "before");
      final Object afterData = read(snapshot, "after");
      final BlockPos pos = new BlockPos((int) read(row, "x"), (int) read(row, "y"), (int) read(row, "z"));
      final ServerLevel level = level(server, (String) read(row, "world"));
      if (beforeData == null || afterData == null || level == null || !level.hasChunkAt(pos)) {
         return false;
      }
      final BlockEntity block = level.getBlockEntity(pos);
      if (block == null || !blockId(block).equals(read(snapshot, "containerType"))) {
         return false;
      }
      final List<Field> fields = HANDLER_FIELDS.get(block.getClass());
      final int field = logged / HANDLER_STRIDE - 1;
      final int slot = logged % HANDLER_STRIDE;
      if (field >= fields.size() || !(value(fields.get(field), block) instanceof IItemHandlerModifiable handler)
            || slot >= handler.getSlots()) {
         return false;
      }
      final Object version = read(snapshot, "dataVersion");
      if (!(log.call(log.decodeStack, level, beforeData, version) instanceof ItemStack before)
            || !(log.call(log.decodeStack, level, afterData, version) instanceof ItemStack after)) {
         return false;
      }
      final ItemStack expected = restore ? before : after;
      final ItemStack target = restore ? after : before;
      // The same rule CervLogger has for a chest: only a slot nobody has touched since.
      if (!ItemStack.matches(handler.getStackInSlot(slot), expected) || target.getCount() > handler.getSlotLimit(slot)) {
         return false;
      }
      handler.setStackInSlot(slot, target.copy());
      block.setChanged();
      return ItemStack.matches(handler.getStackInSlot(slot), target);
   }

   private static ServerLevel level(MinecraftServer server, String name) {
      for (final ServerLevel level : server.getAllLevels()) {
         if (level.dimension().location().toString().equals(name)) {
            return level;
         }
      }
      return null;
   }

   // ---- which block a slot belongs to -----------------------------------------------------

   private static List<BlockEntity> blocksOf(AbstractContainerMenu menu, ServerLevel level) {
      final Set<BlockEntity> out = new LinkedHashSet<>();
      for (final Field field : BLOCK_FIELDS.get(menu.getClass())) {
         Object held = value(field, menu);
         if (held instanceof ContainerLevelAccess access) {
            held = access.evaluate(Level::getBlockEntity).orElse(null);
         }
         if (held instanceof BlockEntity block && block.getLevel() == level && !block.isRemoved()) {
            out.add(block);
         }
      }
      return new ArrayList<>(out);
   }

   private static SlotBefore resolve(List<BlockEntity> blocks, IItemHandler handler, int slot) {
      IItemHandler leaf = handler;
      int index = slot;
      // Two racks side by side show as one inventory.
      for (int depth = 0; depth < 4; depth++) {
         if (leaf instanceof CombinedInvWrapper && inner(leaf, CombinedInvWrapper.class, "itemHandler") instanceof IItemHandler[] parts) {
            IItemHandler found = null;
            for (final IItemHandler part : parts) {
               if (index < part.getSlots()) {
                  found = part;
                  break;
               }
               index -= part.getSlots();
            }
            if (found == null) {
               return null;
            }
            leaf = found;
         } else if (leaf instanceof RangedWrapper && inner(leaf, RangedWrapper.class, "compose") instanceof IItemHandler whole
               && inner(leaf, RangedWrapper.class, "minSlot") instanceof Integer first) {
            leaf = whole;
            index += first;
         } else {
            break;
         }
      }
      if (index < 0 || index >= leaf.getSlots() || index >= HANDLER_STRIDE) {
         return null;
      }
      for (final BlockEntity block : blocks) {
         final List<Field> fields = HANDLER_FIELDS.get(block.getClass());
         for (int i = 0; i < fields.size(); i++) {
            if (value(fields.get(i), block) == leaf) {
               return new SlotBefore(block, leaf, index, HANDLER_STRIDE * (i + 1) + index, leaf.getStackInSlot(index).copy());
            }
         }
      }
      if (blocks.size() != 1) {
         return null;
      }
      return new SlotBefore(blocks.get(0), leaf, index, HANDLER_STRIDE * UNKNOWN_HANDLER + index, leaf.getStackInSlot(index).copy());
   }

   private static String blockId(BlockEntity block) {
      return BuiltInRegistries.BLOCK.getKey(block.getBlockState().getBlock()).toString();
   }

   // ---- reflection ------------------------------------------------------------------------

   /** Instance fields whose declared type is wanted, top of the class hierarchy first. */
   private static ClassValue<List<Field>> fieldsOf(Predicate<Class<?>> wanted) {
      return new ClassValue<>() {
         @Override
         protected List<Field> computeValue(Class<?> owner) {
            final List<Field> out = new ArrayList<>();
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
               final List<Field> here = new ArrayList<>();
               for (final Field field : c.getDeclaredFields()) {
                  if (wanted.test(field.getType()) && !Modifier.isStatic(field.getModifiers()) && field.trySetAccessible()) {
                     here.add(field);
                  }
               }
               out.addAll(0, here);
            }
            return List.copyOf(out);
         }
      };
   }

   private static Object value(Field field, Object owner) {
      try {
         return field.get(owner);
      } catch (IllegalAccessException e) {
         return null;
      }
   }

   private static Object inner(Object wrapper, Class<?> type, String name) {
      try {
         final Field field = type.getDeclaredField(name);
         return field.trySetAccessible() ? field.get(wrapper) : null;
      } catch (ReflectiveOperationException e) {
         return null;
      }
   }

   private static Object read(Object record, String name) {
      try {
         return record.getClass().getMethod(name).invoke(record);
      } catch (ReflectiveOperationException e) {
         throw new IllegalStateException("CervLogger's " + record.getClass().getSimpleName() + " has no " + name, e);
      }
   }

   private static void complain(Throwable e) {
      if (!complained) {
         complained = true;
         LOGGER.error("[omnifix] Passing a change on to CervLogger failed; said once", e);
      }
   }

   private static Api api() {
      if (!looked) {
         looked = true;
         if (ModList.get().isLoaded("cervlogger")) {
            try {
               api = new Api();
               LOGGER.info("[omnifix] Effortless, item handler and Quark transfer changes go to CervLogger");
            } catch (ReflectiveOperationException e) {
               LOGGER.error("[omnifix] CervLogger is not the version this was written for; it will miss Effortless and racks", e);
            }
         }
      }
      return api != null && api.on(null) ? api : null;
   }

   private static final class Api {
      private final Method isRunning;
      private final Method logBlock;
      private final Method logContainer;
      private final Method encodeStack;
      private final Method decodeStack;
      private final Method capture;
      private final Method record;
      private final Field logBlocks;
      private final Field logContainers;

      private Api() throws ReflectiveOperationException {
         final Class<?> logs = Class.forName("net.cervlogger.database.Logs");
         final Class<?> data = Class.forName("net.cervlogger.util.SnapshotData");
         final Class<?> config = Class.forName("net.cervlogger.config.ConfigHandler");
         final Class<?> inventory = Class.forName("net.cervlogger.listener.InventoryListener");
         isRunning = Class.forName("net.cervlogger.CervLogger").getMethod("isRunning");
         logBlock = logs.getMethod("logBlock", String.class, Level.class, BlockPos.class, int.class, String.class, String.class,
               CompoundTag.class, CompoundTag.class);
         logContainer = logs.getMethod("logContainer", String.class, Level.class, BlockPos.class, int.class, String.class,
               int.class, int.class, String.class, String.class, String.class);
         encodeStack = data.getMethod("encodeStack", ServerLevel.class, ItemStack.class);
         decodeStack = data.getMethod("decodeStack", ServerLevel.class, String.class, int.class);
         capture = inventory.getMethod("capture", AbstractContainerMenu.class, ServerPlayer.class);
         record = inventory.getMethod("record", ServerPlayer.class, List.class);
         logBlocks = config.getField("logBlocks");
         logContainers = config.getField("logContainers");
      }

      /** Whether CervLogger is running, and has this kind of logging switched on. */
      private boolean on(Field setting) {
         try {
            return (boolean) isRunning.invoke(null) && (setting == null || setting.getBoolean(null));
         } catch (ReflectiveOperationException e) {
            return false;
         }
      }

      private Object call(Method method, Object... args) {
         try {
            return method.invoke(null, args);
         } catch (InvocationTargetException e) {
            complain(e.getCause());
         } catch (ReflectiveOperationException e) {
            complain(e);
         }
         return null;
      }
   }
}

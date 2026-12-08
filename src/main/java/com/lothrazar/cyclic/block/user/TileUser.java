package com.lothrazar.cyclic.block.user;

import java.lang.ref.WeakReference;
import com.lothrazar.cyclic.ModCyclic;
import com.lothrazar.cyclic.block.TileBlockEntityCyclic;
import com.lothrazar.cyclic.data.PreviewOutlineType;
import com.lothrazar.cyclic.registry.BlockRegistry;
import com.lothrazar.cyclic.registry.TileRegistry;
import com.lothrazar.library.cap.CustomEnergyStorage;
import com.lothrazar.library.cap.ItemStackHandlerWrapper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.ForgeConfigSpec.IntValue;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.jetbrains.annotations.Nullable;

public class TileUser extends TileBlockEntityCyclic implements MenuProvider, WorldlyContainer {

  public static IntValue POWERCONF;
  static final int MAX = 640000;

  static enum Fields {
    REDSTONE, TIMER, TIMERDEL, RENDER, INTERACTTYPE, ENTITIES;
  }

  private boolean returnedItem;
  final ItemStackHandler userSlots = new ItemStackHandler(1) {

    @Override
    public void setStackInSlot(int slot, ItemStack stack) {
      returnedItem = false;
      super.setStackInSlot(slot, stack);
    }

    @Override
    protected void onContentsChanged(int slot) {
      if (getStackInSlot(slot).isEmpty()) {
        returnedItem = false;
      }
      setChanged();
    }
  };
  ItemStackHandler outputSlots = new ItemStackHandler(4);
  CustomEnergyStorage energy = new CustomEnergyStorage(MAX, MAX / 4);
  private final LazyOptional<IEnergyStorage> energyCap = LazyOptional.of(() -> energy);
  private final ItemStackHandlerWrapper inventory = new ItemStackHandlerWrapper(userSlots, outputSlots) {

    @Override
    public ItemStack extractItem(int slot, int amount, boolean simulate) {
      if (slot == 0 && hasReturnedItem()) {
        return userSlots.extractItem(slot, amount, simulate);
      }
      return super.extractItem(slot, amount, simulate);
    }

    @Override
    public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
      return slot == 0 && hasReturnedItem() ? stack : super.insertItem(slot, stack, simulate);
    }

    @Override
    public boolean isItemValid(int slot, ItemStack stack) {
      return !(slot == 0 && hasReturnedItem()) && super.isItemValid(slot, stack);
    }
  };
  private final LazyOptional<IItemHandler> inventoryCap = LazyOptional.of(() -> inventory);
  private WeakReference<FakePlayer> fakePlayer;
  private int timerDelay = 20;
  boolean doHitBreak = false; // was useLeftHand
  boolean entities = false;

  public TileUser(BlockPos pos, BlockState state) {
    super(TileRegistry.USER.get(), pos, state);
    this.needsRedstone = 1;
  }

  boolean hasReturnedItem() {
    return returnedItem && !userSlots.getStackInSlot(0).isEmpty();
  }

  public static void serverTick(Level level, BlockPos blockPos, BlockState blockState, TileUser e) {
    e.tick();
  }

  public static <E extends BlockEntity> void clientTick(Level level, BlockPos blockPos, BlockState blockState, TileUser e) {
    e.tick();
  }

  public void tick() {
    HopperBlockEntity xyz;
    this.syncEnergy();
    if (this.requiresRedstone() && !this.isPowered()) {
      return;
    }
    if (level.isClientSide) { //  || !(level instanceof ServerLevel)
      return;
    }
    if (timer > 0) {
      timer--;
      return;
    }
    //timer is zero so trigger
    timer = timerDelay;
    if (hasReturnedItem()) {
      if (fakePlayer != null && fakePlayer.get() != null) {
        tryDumpFakePlayerInvo(fakePlayer, outputSlots, false);
      }
      return;
    }
    if (fakePlayer == null) {
      fakePlayer = setupBeforeTrigger((ServerLevel) level, "user");
    }
    final int repair = POWERCONF.get();
    if (repair > 0) {
      //we need to pay a cost
      if (energy.getEnergyStored() < repair) {
        //not enough cost
        return;
      }
      //i dont care if result is SUCCESS or FAIL. still drain power every time. 
      //user can turn off with redstone if they want to save power
      energy.extractEnergy(repair, false);
    }
    try {
      // Added to address the broken server side FakePlayer cooldowns we they
      // are not getting decremented causing any item with one to not function correctly.
      var cooldowns = fakePlayer.get().getCooldowns();
      TileBlockEntityCyclic.tryEquipItem(inventoryCap, fakePlayer, 0, InteractionHand.MAIN_HAND);
      var item = fakePlayer.get().getItemInHand(InteractionHand.MAIN_HAND).getItem();
      if (cooldowns.isOnCooldown(item)) {
        cooldowns.removeCooldown(item);
      }
      BlockPos target = this.worldPosition.relative(this.getCurrentFacing());
      if (entities) {
        //do entities
        this.interactEntities(target);
      }
      else {
        //not entities so blocks
        if (doHitBreak) {
          TileBlockEntityCyclic.playerAttackBreakBlock(fakePlayer, level, target, InteractionHand.MAIN_HAND, this.getCurrentFacing());
        }
        else {
          TileBlockEntityCyclic.interactUseOnBlock(fakePlayer, level, target, InteractionHand.MAIN_HAND, null);
        }
      }
      var result = fakePlayer.get().getMainHandItem();
      boolean mainhandChanged = !result.isEmpty() && item != result.getItem();
      TileBlockEntityCyclic.syncEquippedItem(this.userSlots, fakePlayer, 0, InteractionHand.MAIN_HAND);
      // Keep one stack in the GUI slot and grant extraction only after use.
      returnedItem = mainhandChanged;
    }
    catch (Exception e) {
      ModCyclic.LOGGER.error("User action item error", e);
    }
    final boolean dropItemsOnGround = false;
    tryDumpFakePlayerInvo(fakePlayer, this.outputSlots, dropItemsOnGround);
  }

  private void interactEntities(BlockPos target) {
    AABB ab = getEntityRange(target);
    this.level.getEntities(fakePlayer.get(), ab, EntitySelector.NO_SPECTATORS).forEach((entityFound) -> {
      //      ModCyclic.LOGGER.info(worldPosition + "| ??   " + fakePlayer.get().getMainHandItem());
      if (doHitBreak) {
        fakePlayer.get().attack(entityFound);
        //        ModCyclic.LOGGER.info(worldPosition + "| interactEntities ATTACK  " + e);
      }
      else { // interact 
        InteractionResult res = fakePlayer.get().interactOn(entityFound, InteractionHand.MAIN_HAND);
        if (res.consumesAction()) {
          ModCyclic.LOGGER.info(worldPosition + "| entity consume result detected " + res);
        }
      }
    });
  }

  private AABB getEntityRange(BlockPos target) {
    final int r = 1; // TODO radius controls in GUI
    AABB ab = new AABB(target.getX() + r, target.getY(), target.getZ() + r,
        target.getX() - r, target.getY() + 1, target.getZ() - r);
    return ab;
  }

  @Override
  public void setField(int field, int value) {
    switch (Fields.values()[field]) {
      case REDSTONE:
        this.needsRedstone = value % 2;
      break;
      case TIMER:
        this.timer = value;
      break;
      case TIMERDEL:
        this.timerDelay = value;
      break;
      case RENDER:
        this.render = value % PreviewOutlineType.values().length;
      break;
      case INTERACTTYPE: // was LEFTHAND
        this.doHitBreak = value == 1;
      break;
      case ENTITIES:
        this.entities = value == 1;
      break;
    }
  }

  @Override
  public int getField(int field) {
    switch (Fields.values()[field]) {
      case REDSTONE:
        return this.needsRedstone;
      case TIMER:
        return timer;
      case TIMERDEL:
        return timerDelay;
      case RENDER:
        return render;
      case INTERACTTYPE:
        return doHitBreak ? 1 : 0;
      case ENTITIES:
        return entities ? 1 : 0;
    }
    return 0;
  }

  @Override
  public void invalidateCaps() {

    inventoryCap.invalidate();
    energyCap.invalidate();
    super.invalidateCaps();
  }

  @Override
  public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
    if (cap == ForgeCapabilities.ITEM_HANDLER) {
      return inventoryCap.cast();
    }
    if (cap == ForgeCapabilities.ENERGY && POWERCONF.get() > 0) {
      return energyCap.cast();
    }
    return super.getCapability(cap, side);
  }

  @Override
  public void load(CompoundTag tag) {
    timerDelay = tag.getInt("delay");
    energy.deserializeNBT(tag.getCompound(NBTENERGY));
    userSlots.deserializeNBT(tag.getCompound(NBTINV));
    returnedItem = tag.getBoolean("returnedItem");
    doHitBreak = tag.getBoolean("doBreakBlock");
    entities = tag.getBoolean("entities");
    super.load(tag);
  }

  @Override
  public void saveAdditional(CompoundTag tag) {
    tag.putInt("delay", timerDelay);
    tag.put(NBTENERGY, energy.serializeNBT());
    tag.put(NBTINV, userSlots.serializeNBT());
    tag.putBoolean("returnedItem", hasReturnedItem());
    tag.putBoolean("doBreakBlock", doHitBreak);
    tag.putBoolean("entities", entities);
    super.saveAdditional(tag);
  }

  @Override
  public Component getDisplayName() {
    return BlockRegistry.USER.get().getName();
  }

  @Override
  public AbstractContainerMenu createMenu(int i, Inventory playerInventory, Player playerEntity) {
    return new ContainerUser(i, level, worldPosition, playerInventory, playerEntity);
  }

  @Override
  public int[] getSlotsForFace(Direction direction) {
    return inventory.getSlotsForFace(direction);
  }

  @Override
  public boolean canPlaceItemThroughFace(int i, ItemStack itemStack, @Nullable Direction direction) {
    return !(i == 0 && hasReturnedItem()) && inventory.canPlaceItemThroughFace(i, itemStack, direction);
  }

  @Override
  public boolean canTakeItemThroughFace(int i, ItemStack itemStack, Direction direction) {
    return (i == 0 && hasReturnedItem()) || inventory.canTakeItemThroughFace(i, itemStack, direction);
  }
}

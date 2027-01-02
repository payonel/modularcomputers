package com.payonel.modularcomputers.block;

import com.payonel.modularcomputers.device.RoboticPiston;
import com.payonel.modularcomputers.menu.CardHolderMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A robotic piston: a device computers use to push on any of its faces but the one with the cable
 * port ({@link RoboticPistonBlock#push}). Instead of a cable it can take a Bluetooth card, in its one
 * slot. A push's arm goes back on its own ({@link #serverTick}); an extended one stays out until
 * retracted, saved with the block ({@link PistonArms}).
 */
public final class RoboticPistonBlockEntity extends CardHolderBlockEntity {
	private final RoboticPiston device = new RoboticPiston();
	private final PistonArms arms = new PistonArms(() -> level, () -> worldPosition, this::setChanged, device::pulled);
	private static final String EXTENDED = "extended";

	public RoboticPistonBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlocks.ROBOTIC_PISTON_ENTITY, pos, state, 1);
		device.labelIn(name.label());
		device.onChange(() -> ChunkMarks.changed(level, worldPosition));
		device.blockedBy(face -> level == null ? null : RoboticPistonBlock.blocker(level, worldPosition, side(face)),
			face -> level == null ? null
				: net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(worldPosition.relative(side(face))).getBlock()).toString());
		// Device calls come on the server thread: its arms move in the world right then.
		device.moveWith((face, motion) -> {
			net.minecraft.core.Direction direction = side(face);
			if (level == null || level.isClientSide()) {
				return motion == RoboticPiston.Motion.RETRACT ? RoboticPiston.Moved.ALREADY : RoboticPiston.Moved.CANNOT_PUSH;
			}
			if (direction == getBlockState().getValue(RoboticPistonBlock.PORT)) {
				return RoboticPiston.Moved.CABLE; // (its cable port's side: no arm there)
			}
			return arms.move(direction, motion, getBlockState().getBlock() instanceof RoboticPistonBlock piston && piston.sticky());
		});
	}

	/** The world's side a face of its own is (its front as its block faces). */
	private net.minecraft.core.Direction side(com.payonel.modularcomputers.device.Face face) {
		return com.payonel.modularcomputers.entity.FieldProjector.Frame.of(net.minecraft.world.phys.Vec3.atCenterOf(worldPosition),
			getBlockState().getValue(RoboticPistonBlock.FACING)).side(face);
	}

	/** Server, every tick: its move counts down, and its arms whose push is over go back. */
	void serverTick() {
		device.tick(); // (a move running counts down: its command ends as its arm has moved)
		arms.tick();
	}

	@Override
	protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) {
		super.saveAdditional(output);
		output.store(EXTENDED, com.mojang.serialization.Codec.STRING.listOf(), arms.extended());
		DeviceSave.save(output, DEVICE, device); // (its events and a move under way: a save isn't a power cut)
	}

	/** Its device's saved state's key. */
	private static final String DEVICE = "device";

	@Override
	protected void loadAdditional(net.minecraft.world.level.storage.ValueInput input) {
		super.loadAdditional(input);
		arms.extended(input.read(EXTENDED, com.mojang.serialization.Codec.STRING.listOf()).orElse(java.util.List.of()));
		DeviceSave.load(input, DEVICE, device);
	}

	/** Its one slot is the radio slot: a Bluetooth card there links it to its computer instead of a cable. */
	@Override
	public int radioSlot() {
		return 0;
	}

	/** The piston as a bus device. */
	public RoboticPiston device() {
		return device;
	}

	@Override
	public AbstractContainerMenu createMenu(int id, Inventory inventory, Player player) {
		return CardHolderMenu.piston(id, inventory, cards(), worldPosition, ContainerLevelAccess.create(level, worldPosition), getBlockState().getBlock());
	}
}

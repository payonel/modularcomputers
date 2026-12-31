package com.payonel.modularcomputers.machine;

/** Whether a test's program has parked: sleeping for good ({@link Program#park}), as the tests' programs end (or it's stopped). */
public final class Parked {
	private Parked() {
	}

	public static boolean parked(Machine machine) {
		return machine.runner().map(com.payonel.modularcomputers.runtime.Runner::parked).orElse(true);
	}
}

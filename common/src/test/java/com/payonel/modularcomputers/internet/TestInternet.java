package com.payonel.modularcomputers.internet;

import com.payonel.modularcomputers.config.ModConfig;
import com.payonel.modularcomputers.device.InternetCard;
import java.util.List;
import java.util.Properties;

/**
 * The internet a test's cards reach: its own web server, on the loopback, with time enough for a
 * loaded host (the default timeouts are short, and a test's server may hold an answer back). One for
 * every card, so whoever uses it has the {@code InternetCard.policy} lock.
 */
public final class TestInternet {
	private static final String PATIENT_CONNECT = "10";
	private static final String PATIENT_READ = "30";

	private TestInternet() {
	}

	/** Cards reach the loopback, and wait for it. */
	public static void local() {
		Properties patient = new Properties();
		patient.setProperty(ModConfig.INTERNET_CONNECT_TIMEOUT.key(), PATIENT_CONNECT);
		patient.setProperty(ModConfig.INTERNET_READ_TIMEOUT.key(), PATIENT_READ);
		ModConfig.apply(patient);
		InternetCard.policyFrom(() -> new InternetPolicy(true, List.of("127.0.0.1"), List.of()));
	}

	/** And their programs may have one of this machine's ports, free as this is asked, for listening and UDP: which. */
	public static int ports() throws java.io.IOException {
		int port;
		try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
			port = free.getLocalPort();
		}
		InternetCard.policyFrom(() -> new InternetPolicy(true, List.of("127.0.0.1"), List.of()).withPorts(true, true, String.valueOf(port)));
		return port;
	}

	/** The defaults again. */
	public static void restore() {
		InternetCard.policyFrom(() -> InternetPolicy.DEFAULT);
		ModConfig.apply(new Properties());
	}
}

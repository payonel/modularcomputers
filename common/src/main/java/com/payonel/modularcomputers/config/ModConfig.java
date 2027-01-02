package com.payonel.modularcomputers.config;

import com.payonel.modularcomputers.ModularComputers;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.device.InternetCard;
import com.payonel.modularcomputers.device.RingDepths;
import com.payonel.modularcomputers.entity.GolemWayfinder;
import com.payonel.modularcomputers.internet.InternetLimits;
import com.payonel.modularcomputers.internet.InternetPolicy;
import com.payonel.modularcomputers.platform.Platform;
import com.payonel.modularcomputers.power.BatteryTier;
import com.payonel.modularcomputers.runtime.CpuCores;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The mod's settings, in {@code config/modularcomputers.properties} in the game folder: Java's
 * properties, a line a setting ({@code key: value}), grouped under comments. It's written with the
 * defaults the first time the game starts, and a setting a file is missing (written by another
 * version) is added to it at its default. {@code /modularcomputers reload} rereads it without
 * restarting; a server sends its settings that clients show to the players who join it
 * ({@code SettingsPayload}).
 * <p>
 * Every setting's default is {@link Defaults}', and its key is its path there (the user's,
 * 2026-11-18): {@code Defaults.Power.Cost.Robot.WALK} is {@code power.cost.robot.walk}. A value missing or not
 * understood takes its default, with a warning; a key that's no setting is warned of too
 * and ignored.
 */
public final class ModConfig {
	public static final String FILE_NAME = ModularComputers.MOD_ID + ".properties";

	/** A setting: its key (its path in {@link Defaults}) and its default (the constant there). */
	public record Setting(String key, Object fallback) {
		/** Its default as the file writes it. */
		String text() {
			return fallback instanceof Double number ? format(number) : String.valueOf(fallback);
		}
	}

	/** Settings explained together: their comment, then them. */
	private record Block(String comment, List<Setting> settings) {
	}

	/** A group of settings, its header comment and its blocks, as written to the file. */
	private record Group(String comment, List<Block> blocks) {
	}

	public static final Setting CPU_CORES = new Setting("computer.cpu_cores", Defaults.Computer.CPU_CORES);
	/** How many days a full battery of each tier lasts, by tier. */
	public static final List<Setting> BATTERY_DURATIONS = List.of(
		new Setting("power.battery.tier1.duration", Defaults.Power.Battery.Tier1.DURATION),
		new Setting("power.battery.tier2.duration", Defaults.Power.Battery.Tier2.DURATION),
		new Setting("power.battery.tier3.duration", Defaults.Power.Battery.Tier3.DURATION));
	public static final Setting TIER2_RECHARGE_RATE = new Setting("power.battery.tier2.recharge_rate", Defaults.Power.Battery.Tier2.RECHARGE_RATE);
	public static final Setting CHARGING_PAD_RATE = new Setting("power.rate.charging_pad", Defaults.Power.Rate.CHARGING_PAD);
	/** A CPU's draws by tier: running, then waiting, each tier's. */
	public static final List<Setting> CPU_DRAWS = List.of(
		new Setting("power.draw.cpu.tier1.running", Defaults.Power.Draw.Cpu.Tier1.RUNNING),
		new Setting("power.draw.cpu.tier1.waiting", Defaults.Power.Draw.Cpu.Tier1.WAITING),
		new Setting("power.draw.cpu.tier2.running", Defaults.Power.Draw.Cpu.Tier2.RUNNING),
		new Setting("power.draw.cpu.tier2.waiting", Defaults.Power.Draw.Cpu.Tier2.WAITING),
		new Setting("power.draw.cpu.tier3.running", Defaults.Power.Draw.Cpu.Tier3.RUNNING),
		new Setting("power.draw.cpu.tier3.waiting", Defaults.Power.Draw.Cpu.Tier3.WAITING));
	public static final Setting TERMINAL_DRAW = new Setting("power.draw.terminal", Defaults.Power.Draw.TERMINAL);
	public static final Setting SOUND_CARD_DRAW = new Setting("power.draw.sound_card", Defaults.Power.Draw.SOUND_CARD);
	public static final Setting MOTION_SENSOR_DRAW = new Setting("power.draw.motion_sensor", Defaults.Power.Draw.MOTION_SENSOR);
	public static final Setting AUDIO_SENSOR_DRAW = new Setting("power.draw.audio_sensor", Defaults.Power.Draw.AUDIO_SENSOR);
	public static final Setting WIRED_DRAW = new Setting("power.draw.network.wired", Defaults.Power.Draw.Network.WIRED);
	public static final Setting WIRELESS_DRAW = new Setting("power.draw.network.wireless", Defaults.Power.Draw.Network.WIRELESS);
	public static final Setting INTERNET_DRAW = new Setting("power.draw.internet", Defaults.Power.Draw.INTERNET);
	public static final Setting DISK_STATION_DRAW = new Setting("power.draw.disk_station", Defaults.Power.Draw.DISK_STATION);
	/** A disk's draw by tier. */
	public static final List<Setting> DISK_DRAWS = List.of(
		new Setting("power.draw.disk.tier1", Defaults.Power.Draw.Disk.TIER1),
		new Setting("power.draw.disk.tier2", Defaults.Power.Draw.Disk.TIER2),
		new Setting("power.draw.disk.tier3", Defaults.Power.Draw.Disk.TIER3));
	public static final Setting PHOTOMASK_DRAW = new Setting("power.draw.photomask", Defaults.Power.Draw.PHOTOMASK);
	public static final Setting WALK = new Setting("power.cost.robot.walk", Defaults.Power.Cost.Robot.WALK);
	public static final Setting TURN = new Setting("power.cost.robot.turn", Defaults.Power.Cost.Robot.TURN);
	public static final Setting HAND = new Setting("power.cost.robot.hand", Defaults.Power.Cost.Robot.HAND);
	public static final Setting THRUSTERS = new Setting("power.cost.robot.thrusters", Defaults.Power.Cost.Robot.THRUSTERS);
	public static final Setting PHOTOMASK_TURN = new Setting("power.cost.photomask.turn", Defaults.Power.Cost.Photomask.TURN);
	public static final Setting REDSTONE_CHANGE = new Setting("power.cost.redstone.change", Defaults.Power.Cost.Redstone.CHANGE);
	public static final Setting PISTON_PUSH = new Setting("power.cost.robotic_piston.push", Defaults.Power.Cost.RoboticPiston.PUSH);
	public static final Setting PISTON_FLYING = new Setting("power.cost.robotic_piston.flying", Defaults.Power.Cost.RoboticPiston.FLYING);
	public static final Setting FIELD_HOLD = new Setting("power.cost.field.hold", Defaults.Power.Cost.Field.HOLD);
	public static final Setting FIELD_MOVE = new Setting("power.cost.field.move", Defaults.Power.Cost.Field.MOVE);
	public static final Setting CRAFT = new Setting("power.cost.crafting.craft", Defaults.Power.Cost.Crafting.CRAFT);
	public static final Setting CRAFTING_MOVE = new Setting("power.cost.crafting.move", Defaults.Power.Cost.Crafting.MOVE);
	public static final Setting DISK_STATION_ACTION = new Setting("power.cost.disk_station.action", Defaults.Power.Cost.DiskStation.ACTION);
	public static final Setting WIRED_SEND = new Setting("power.cost.network.wired_send", Defaults.Power.Cost.Network.WIRED_SEND);
	public static final Setting WIRELESS_SEND = new Setting("power.cost.network.wireless_send_per_block", Defaults.Power.Cost.Network.WIRELESS_SEND_PER_BLOCK);
	public static final Setting INTERNET_REQUEST = new Setting("power.cost.internet.request", Defaults.Power.Cost.Internet.REQUEST);
	public static final Setting INTERNET_DATA = new Setting("power.cost.internet.data", Defaults.Power.Cost.Internet.DATA);
	public static final Setting TERMINAL_WRITE = new Setting("power.cost.terminal.write", Defaults.Power.Cost.Terminal.WRITE);
	/** Every device's ring depth; a type's own is opt-in ({@link #ringDepthKey}), with no default of its own: this. */
	public static final Setting RING_DEPTH = new Setting("device.ring_depth.all", Defaults.Device.RingDepth.ALL);
	public static final Setting DISK_OPEN_FILES = new Setting("device.disk.open_files", Defaults.Device.Disk.OPEN_FILES);
	public static final Setting MOTION_SENSOR_INTERVAL = new Setting("device.motion_sensor.interval", Defaults.Device.MotionSensor.INTERVAL);
	public static final Setting MOTION_SENSOR_THRESHOLD = new Setting("device.motion_sensor.threshold", Defaults.Device.MotionSensor.THRESHOLD);
	public static final Setting INTERNET_ENABLED = new Setting("internet.enabled", Defaults.Internet.ENABLED);
	public static final Setting INTERNET_ALLOW = new Setting("internet.allow", Defaults.Internet.ALLOW);
	public static final Setting INTERNET_DENY = new Setting("internet.deny", Defaults.Internet.DENY);
	public static final Setting INTERNET_DENY_PORTS = new Setting("internet.deny_ports", Defaults.Internet.DENY_PORTS);
	public static final Setting INTERNET_LAN = new Setting("internet.lan", Defaults.Internet.LAN);
	public static final Setting INTERNET_IPV6 = new Setting("internet.ipv6", Defaults.Internet.IPV6);
	public static final Setting INTERNET_TCP = new Setting("internet.tcp", Defaults.Internet.TCP);
	public static final Setting INTERNET_LISTEN = new Setting("internet.listen", Defaults.Internet.LISTEN);
	public static final Setting INTERNET_UDP = new Setting("internet.udp", Defaults.Internet.UDP);
	public static final Setting INTERNET_LISTEN_PORTS = new Setting("internet.listen_ports", Defaults.Internet.LISTEN_PORTS);
	public static final Setting INTERNET_LISTEN_BACKLOG = new Setting("internet.listen_backlog", Defaults.Internet.LISTEN_BACKLOG);
	public static final Setting INTERNET_CONNECTION_BUFFER = new Setting("internet.connection_buffer_kib", Defaults.Internet.CONNECTION_BUFFER_KIB);
	public static final Setting INTERNET_WRITE_TIMEOUT = new Setting("internet.write_timeout", Defaults.Internet.WRITE_TIMEOUT);
	public static final Setting INTERNET_RESPONSE_BUFFER = new Setting("internet.response_buffer_kib", Defaults.Internet.RESPONSE_BUFFER_KIB);
	public static final Setting INTERNET_CONNECT_TIMEOUT = new Setting("internet.connect_timeout", Defaults.Internet.CONNECT_TIMEOUT);
	public static final Setting INTERNET_READ_TIMEOUT = new Setting("internet.read_timeout", Defaults.Internet.READ_TIMEOUT);
	public static final Setting INTERNET_REQUEST_TIMEOUT = new Setting("internet.request_timeout", Defaults.Internet.REQUEST_TIMEOUT);
	public static final Setting INTERNET_MAX_HEADER = new Setting("internet.max_header_kib", Defaults.Internet.MAX_HEADER_KIB);
	public static final Setting INTERNET_MAX_UPLOAD = new Setting("internet.max_upload_kib", Defaults.Internet.MAX_UPLOAD_KIB);
	public static final Setting INTERNET_REQUESTS_PER_CARD = new Setting("internet.requests_per_card", Defaults.Internet.REQUESTS_PER_CARD);
	public static final Setting INTERNET_REQUESTS_PER_SERVER = new Setting("internet.requests_per_server", Defaults.Internet.REQUESTS_PER_SERVER);
	public static final Setting PATHFINDING_RANGE = new Setting("robot.pathfinding_range", Defaults.Robot.PATHFINDING_RANGE);
	public static final Setting TURN_SPEED = new Setting("robot.turn_speed", Defaults.Robot.TURN_SPEED);
	/** Where a type's own ring depth is: this, then its /sys class's name ({@code device.ring_depth.robotics}). */
	public static final String RING_DEPTH_TYPE_PREFIX = "device.ring_depth.";

	/** The file's groups, in order: every setting, explained. */
	private static final List<Group> GROUPS = List.of(
		new Group("""
			# computer: the computers themselves.
			""", List.of(
			new Block("""
				# How many computers run their Lua at once: the server's cores they may use together. A busy
				# computer runs as fast as it can on one, taking turns with the others when there are more
				# computers than cores; a computer waiting (for a key, a device, the server) holds none.
				# A whole count, 1 or more.
				""", List.of(CPU_CORES)))),
		new Group("""
			# power.battery: the batteries that run computers.
			""", List.of(
			new Block("""
				# How many Minecraft days (20 minutes each) a full battery of each tier runs a computer
				# (its CPU running, and its screen). 0 means it never runs out. Fractions work: 0.5 is ten minutes.
				# A day is counted at the default draws (a tier 1 CPU running and a screen, 110 a tick), so a
				# battery holds a fixed amount of power: with power.draw set higher, it runs out sooner.
				""", BATTERY_DURATIONS),
			new Block("""
				# How fast a tier 2 battery recharges itself while not in use, as a share of what a running
				# computer draws: 0.5 takes two seconds of rest to charge one second of running;
				# 1 charges as fast as it runs; 0 turns it off.
				""", List.of(TIER2_RECHARGE_RATE)))),
		new Group("""
			# power.rate: how fast blocks give power, in ticks of a running CPU's power each tick. 0 or more.
			""", List.of(
			new Block("""
				# What a charging pad gives the robot on it.
				""", List.of(CHARGING_PAD_RATE)))),
		new Group("""
			# power.draw: what devices draw each tick they have power, in power units a tick (a watt each).
			# Their work costs more (power.cost). Whole numbers, 0 or more; 0 makes one free. A change
			# reaches devices already built, from the next time their power is counted.
			""", List.of(
			new Block("""
				# A CPU of each tier: each tick it runs, and each tick it waits for an interrupt. Off, nothing.
				""", CPU_DRAWS),
			new Block("""
				# A screen, each tick it has power.
				""", List.of(TERMINAL_DRAW)),
			new Block("""
				# A sound card, a motion sensor and an audio sensor.
				""", List.of(SOUND_CARD_DRAW, MOTION_SENSOR_DRAW, AUDIO_SENSOR_DRAW)),
			new Block("""
				# Network cards at rest: a wired card, a WLAN card (its radio listening).
				""", List.of(WIRED_DRAW, WIRELESS_DRAW)),
			new Block("""
				# An internet card at rest, and a Disk Station at rest.
				""", List.of(INTERNET_DRAW, DISK_STATION_DRAW)),
			new Block("""
				# A disk of each tier.
				""", DISK_DRAWS),
			new Block("""
				# A photomask, idling (each turn of its work costs power.cost.photomask.turn more).
				""", List.of(PHOTOMASK_DRAW)))),
		new Group("""
			# power.cost: what devices' actions cost, in ticks of a running CPU's power: 100 power units, a
			# tier 1's default draw, whatever power.draw sets. Fractions work; 0 makes one free.
			""", List.of(
			new Block("""
				# The bot golem's robotics: each block walked, each turn, each action with its hand (a use, a
				# swing, a store into a container, a take from one), and each tick its thrusters fire.
				""", List.of(WALK, TURN, HAND, THRUSTERS)),
			new Block("""
				# A photomask: each turn of its work, on a computer's power or its own. A turn of its crank by
				# hand charges a turn of work and its idle draw till its next turn (power.draw.photomask), and
				# its buffer holds four cranks.
				""", List.of(PHOTOMASK_TURN)),
			new Block("""
				# A redstone card: each change of an output.
				""", List.of(REDSTONE_CHANGE)),
			new Block("""
				# A robotic piston and a piston card: each push, extend or retract, for each block it moves or
				# tries to (one, for the arm alone); and how many times as much it costs a flying robot's card.
				""", List.of(PISTON_PUSH, PISTON_FLYING)),
			new Block("""
				# An energy field card: each tick it holds something, and each block it moves it.
				""", List.of(FIELD_HOLD, FIELD_MOVE)),
			new Block("""
				# A crafting card: each craft, and each move of items (between its slots, into its robot's hand,
				# to or from a container, a pickup, a drop).
				""", List.of(CRAFT, CRAFTING_MOVE)),
			new Block("""
				# A Disk Station: each action (a format, wipe, clone, install or update).
				""", List.of(DISK_STATION_ACTION)),
			new Block("""
				# Network cards: each frame a wired card sends; each frame a WLAN card sends, for each block of
				# its strength (a farther signal costs more).
				""", List.of(WIRED_SEND, WIRELESS_SEND)),
			new Block("""
				# An internet card: each request or connection, and each 4 KiB of a body read, or of a connection's
				# data read or written.
				""", List.of(INTERNET_REQUEST, INTERNET_DATA)),
			new Block("""
				# A screen: each write to it, whatever its length.
				""", List.of(TERMINAL_WRITE)))),
		new Group("""
			# device: every device on a bus.
			""", List.of(
			new Block("""
				# How many items each of a device's queues holds for its computer's program. A lossy queue (a sensor's
				# sightings, a card's changes, a log) keeps all that comes within a tick, then drops its oldest down
				# to this, and the next one read says how many went: raise it if programs lose too many. A lossless one (how each action a program gave went, a network card's frames) is
				# never dropped from: full, it refuses more until the program reads some. device.ring_depth.all is
				# every device's; a type sets its own with device.ring_depth.<type> (device.ring_depth.robotics,
				# .redstone, .motion, .network...), which isn't set unless you add it. Each a whole count, 1 or more.
				""", List.of(RING_DEPTH)),
			new Block("""
				# A disk: how many files it has open at once, all its computer's programs together (a whole number, 0
				# or more, 0 for no limit). Each costs the server a little memory, and no open file of its own.
				""", List.of(DISK_OPEN_FILES)),
			new Block("""
				# A motion sensor: how often it looks for creatures that moved, in ticks (a tick is a twentieth of a
				# second; a whole count, 1 or more), and how far one must have moved since its last look to be an
				# event, in blocks along any one way (a number, 0 or more; 0 makes every creature it sees at each
				# look an event, moved or not). A creature it didn't see at its last look is always one.
				""", List.of(MOTION_SENSOR_INTERVAL, MOTION_SENSOR_THRESHOLD)))),
		new Group("""
			# internet: internet cards, HTTP and HTTPS requests and TCP connections from computers, made by this
			# server. By default they reach only the public internet: never this machine (localhost), its network (10.x,
			# 192.168.x...), link-local addresses (169.254.x: a cloud's metadata), or other private and reserved
			# ranges.
			""", List.of(
			new Block("""
				# false turns them off.
				""", List.of(INTERNET_ENABLED)),
			new Block("""
				# Whether programs may open raw TCP connections (an IRC client, say), not only make HTTP requests.
				""", List.of(INTERNET_TCP)),
			new Block("""
				# What cards may use, requests and connections alike, true or false: lan, this server's own network
				# (10.x, 172.16-31.x, 192.168.x; never this machine itself); ipv6, IPv6 addresses (false: a host
				# is reached by its IPv4 addresses, or not at all).
				""", List.of(INTERNET_LAN, INTERNET_IPV6)),
			new Block("""
				# Hosts, domains (.example.com) or ranges (203.0.113.0/24), comma-separated: allow, ones reached
				# though they'd be refused (a LAN service you mean computers to use); deny, ones also refused.
				# A deny wins.
				""", List.of(INTERNET_ALLOW, INTERNET_DENY)),
			new Block("""
				# Ports refused on any host, comma-separated (25 is mail servers': no spam from this server).
				""", List.of(INTERNET_DENY_PORTS)),
			new Block("""
				# Whether programs may use this server's own ports, true or false: listen, to take TCP connections
				# from other computers (a web server in the world); udp, to send and take UDP datagrams. Who
				# reaches the ports is this server's network's to say (its firewall, its router): cards take
				# whoever comes.
				""", List.of(INTERNET_LISTEN, INTERNET_UDP)),
			new Block("""
				# The ports programs may choose for either, comma-separated, ranges too (25600-25699); no other is
				# given them. One that only sends datagrams needs none: it gets any free one.
				""", List.of(INTERNET_LISTEN_PORTS)),
			new Block("""
				# How many connections wait on each port for the program to accept them; one more is turned away.
				# A whole count, 1 or more.
				""", List.of(INTERNET_LISTEN_BACKLOG)),
			new Block("""
				# How much a connection holds each way, in KiB, in the computer's own memory: what came and waits
				# for the program, and what the program wrote and waits to go. A UDP port holds as much of what
				# came. A whole count, 1 or more.
				""", List.of(INTERNET_CONNECTION_BUFFER)),
			new Block("""
				# How long connecting may take, a request's or a connection's, in seconds; and how long a closed
				# connection may go on with nothing of what's left to send taken. Each 0 or more, 0 for no limit;
				# fractions work.
				""", List.of(INTERNET_CONNECT_TIMEOUT, INTERNET_WRITE_TIMEOUT)),
			new Block("""
				# How much of a response's body each request holds unread, in KiB, before its download waits for
				# the program to read it. A whole count, 1 or more.
				""", List.of(INTERNET_RESPONSE_BUFFER)),
			new Block("""
				# How long a request may take, in seconds: waiting with nothing read; and in all, from its start to
				# its end, the time its download waits for the program counted. Each 0 or more, 0 for no limit;
				# fractions work. A request past one fails, timed out.
				""", List.of(INTERNET_READ_TIMEOUT, INTERNET_REQUEST_TIMEOUT)),
			new Block("""
				# How big, in KiB: the most a response's status line and headers may take together (past it, the
				# request fails); the most a request's own body may be (an upload: past it, the request isn't
				# made). Each a whole count, 1 or more.
				""", List.of(INTERNET_MAX_HEADER, INTERNET_MAX_UPLOAD)),
			new Block("""
				# How many requests may be open at once: on one card, and running on the whole server (every
				# card's: each runs on a thread of its own). A connection is one while it connects, never once it
				# has. Past either, a request isn't made. Each a whole number, 0 or more, 0 for no limit.
				""", List.of(INTERNET_REQUESTS_PER_CARD, INTERNET_REQUESTS_PER_SERVER)))),
		new Group("""
			# robot: the bot golem (what its robotics costs is power.cost.robot).
			""", List.of(
			new Block("""
				# How far its pathfinding searches, in blocks walked. A walk keeps to its line, and where
				# something stops it, searches once, within this, for its way back onto the line past it (and no
				# more places than the game's own budget for a search this far: 16 a block); none found, the walk
				# ends blocked. A walk itself goes however far it's told. A flight's way is found whole within
				# this, or not at all. A whole count, 1 or more.
				""", List.of(PATHFINDING_RANGE)),
			new Block("""
				# How fast it turns, in degrees a tick (a tick is a twentieth of a second): 18 turns a right
				# angle in five ticks. More than 0; 90 or more turns a right angle in one tick.
				""", List.of(TURN_SPEED)))));

	/** What the internet cards may reach, as last loaded (the server's: clients never use it). */
	private static volatile InternetPolicy internet = InternetPolicy.DEFAULT;
	/** Internet cards' timeouts, sizes and counts, as last loaded (the server's). */
	private static volatile InternetLimits internetLimits = internetLimits(new Values(new Properties()));
	/** What actions cost and blocks give, as last loaded. */
	private static volatile PowerCosts costs = costs(new Values(new Properties()));
	/** What devices draw, as last loaded (or as a server sent them, on its players' games). */
	private static volatile PowerDraws draws = draws(new Values(new Properties()));

	private ModConfig() {
	}

	/** How far a bot golem turns a tick, in degrees, as last loaded. */
	private static volatile double turnSpeed = Defaults.Robot.TURN_SPEED;

	public static double turnSpeed() {
		return turnSpeed;
	}

	/** How many files a disk has open at once (0: no limit), as last loaded. */
	private static volatile int openFiles = Defaults.Device.Disk.OPEN_FILES;

	/** How many files a disk has open at once, 0 for no limit: read as each is opened, so a reload reaches every disk. */
	public static int openFiles() {
		return openFiles;
	}

	/** How often a motion sensor looks, in ticks, and how far a creature must move to count, in blocks, as last loaded. */
	private static volatile int motionSensorInterval = Defaults.Device.MotionSensor.INTERVAL;
	private static volatile double motionSensorThreshold = Defaults.Device.MotionSensor.THRESHOLD;

	/** How often a motion sensor looks for creatures that moved, in ticks: read at each tick, so a reload reaches sensors placed. */
	public static int motionSensorInterval() {
		return motionSensorInterval;
	}

	/** How far a creature must have moved since a motion sensor's last look to be an event, in blocks along any one way. */
	public static double motionSensorThreshold() {
		return motionSensorThreshold;
	}

	/** Internet cards' timeouts, sizes and counts, as last loaded: each request takes them as it starts. */
	public static InternetLimits internetLimits() {
		return internetLimits;
	}

	public static InternetPolicy internet() {
		return internet;
	}

	/** What devices' actions cost and the rates blocks give power at, as last loaded (the server's). */
	public static PowerCosts costs() {
		return costs;
	}

	/** What devices draw, as last loaded: read as their power's settled, so a reload reaches them all. */
	public static PowerDraws draws() {
		return draws;
	}

	/** A player's game: the server's draws, which its tooltips show ({@code SettingsPayload}). */
	public static void useDraws(PowerDraws server) {
		draws = server;
	}

	/** Every setting the file has, in its order. */
	public static List<Setting> settings() {
		return GROUPS.stream().flatMap(group -> group.blocks().stream()).flatMap(block -> block.settings().stream()).toList();
	}

	/** The setting for one type's own ring depth: its /sys class's name, under {@link #RING_DEPTH_TYPE_PREFIX}. */
	public static String ringDepthKey(DeviceType type) {
		return RING_DEPTH_TYPE_PREFIX + type.name().toLowerCase(Locale.ROOT);
	}

	public static Path path() {
		return Platform.INSTANCE.configDir().resolve(FILE_NAME);
	}

	/**
	 * Reads the settings file, writing the defaults first if there isn't one, and adding any
	 * settings it doesn't have yet.
	 */
	public static List<String> load() {
		return load(path());
	}

	/** Loads this file: what it warned of (each logged too). */
	public static List<String> load(Path path) {
		try {
			if (!Files.exists(path)) {
				Files.createDirectories(path.getParent());
				Files.writeString(path, defaults());
			}
			Properties properties = new Properties();
			try (Reader reader = Files.newBufferedReader(path)) {
				properties.load(reader);
			}
			String missing = missing(properties);
			if (!missing.isEmpty()) {
				Files.writeString(path, missing, StandardOpenOption.APPEND); // new settings show up to edit
			}
			return apply(properties);
		} catch (IOException e) {
			ModularComputers.LOGGER.warn("Couldn't read {}; using the defaults", path, e);
			return apply(new Properties());
		}
	}

	/** Sets every setting from these properties; missing or bad ones get their defaults. What it warned of (each logged too). */
	public static List<String> apply(Properties properties) {
		Values values = new Values(properties);
		for (BatteryTier tier : BatteryTier.values()) {
			tier.setDays(values.number(BATTERY_DURATIONS.get(tier.ordinal()), "0 or more days"));
		}
		BatteryTier.TIER_2.setRechargeRate(values.number(TIER2_RECHARGE_RATE, "a rate of 0 or more"));
		RingDepths.configure(ringDepths(values));
		CpuCores.configure(values.count(CPU_CORES));
		GolemWayfinder.configure(values.count(PATHFINDING_RANGE));
		turnSpeed = values.positive(TURN_SPEED, "a number of degrees more than 0");
		openFiles = values.whole(DISK_OPEN_FILES, "a whole number of files, 0 or more (0: no limit)");
		motionSensorInterval = values.count(MOTION_SENSOR_INTERVAL);
		motionSensorThreshold = values.number(MOTION_SENSOR_THRESHOLD, "a number of blocks, 0 or more");
		InternetCard.responseBuffer(values.count(INTERNET_RESPONSE_BUFFER));
		internetLimits = internetLimits(values);
		internet = new InternetPolicy(values.flag(INTERNET_ENABLED), values.list(INTERNET_ALLOW), values.list(INTERNET_DENY),
			values.ports(INTERNET_DENY_PORTS), values.flag(INTERNET_TCP), values.flag(INTERNET_LAN), values.flag(INTERNET_IPV6),
			values.flag(INTERNET_LISTEN), values.flag(INTERNET_UDP), values.ranges(INTERNET_LISTEN_PORTS));
		costs = costs(values);
		draws = draws(values);
		values.unknown();
		return values.warnings;
	}

	/** What actions cost, from these values. */
	private static PowerCosts costs(Values values) {
		return new PowerCosts(PowerCosts.exact(values.cost(WALK)), PowerCosts.units(values.cost(TURN)), PowerCosts.units(values.cost(HAND)),
			PowerCosts.units(values.cost(THRUSTERS)), PowerCosts.units(values.cost(REDSTONE_CHANGE)), PowerCosts.units(values.cost(PISTON_PUSH)),
			values.number(PISTON_FLYING, "how many times as much, a number, 0 or more"),
			PowerCosts.units(values.cost(FIELD_HOLD)), PowerCosts.units(values.cost(FIELD_MOVE)), PowerCosts.units(values.cost(CRAFT)),
			PowerCosts.units(values.cost(CRAFTING_MOVE)), PowerCosts.units(values.cost(DISK_STATION_ACTION)), PowerCosts.units(values.cost(WIRED_SEND)),
			PowerCosts.exact(values.cost(WIRELESS_SEND)), PowerCosts.units(values.cost(INTERNET_REQUEST)), PowerCosts.units(values.cost(INTERNET_DATA)),
			PowerCosts.units(values.cost(TERMINAL_WRITE)), PowerCosts.units(values.cost(CHARGING_PAD_RATE)), PowerCosts.units(values.cost(PHOTOMASK_TURN)));
	}

	/** Internet cards' limits, from these values. */
	private static InternetLimits internetLimits(Values values) {
		String seconds = "a number of seconds, 0 or more (0: no limit)";
		String requests = "a whole number of requests, 0 or more (0: no limit)";
		return InternetLimits.of(values.number(INTERNET_CONNECT_TIMEOUT, seconds), values.number(INTERNET_READ_TIMEOUT, seconds),
			values.number(INTERNET_WRITE_TIMEOUT, seconds), values.number(INTERNET_REQUEST_TIMEOUT, seconds), values.count(INTERNET_MAX_HEADER),
			values.count(INTERNET_MAX_UPLOAD), values.count(INTERNET_CONNECTION_BUFFER),
			values.whole(INTERNET_REQUESTS_PER_CARD, requests), values.whole(INTERNET_REQUESTS_PER_SERVER, requests),
			values.count(INTERNET_LISTEN_BACKLOG));
	}

	/** What devices draw, from these values. */
	private static PowerDraws draws(Values values) {
		List<PowerDraws.Cpu> cpu = new ArrayList<>();
		for (int at = 0; at < CPU_DRAWS.size(); at += 2) { // (a tier's running, then its waiting)
			cpu.add(new PowerDraws.Cpu(values.draw(CPU_DRAWS.get(at)), values.draw(CPU_DRAWS.get(at + 1))));
		}
		return new PowerDraws(cpu, values.draw(TERMINAL_DRAW), values.draw(SOUND_CARD_DRAW), values.draw(MOTION_SENSOR_DRAW),
			values.draw(AUDIO_SENSOR_DRAW), values.draw(WIRED_DRAW), values.draw(WIRELESS_DRAW), values.draw(INTERNET_DRAW),
			values.draw(DISK_STATION_DRAW), DISK_DRAWS.stream().map(values::draw).toList(), values.draw(PHOTOMASK_DRAW));
	}

	/** Ring depths: everyone's, then a type's own where it's set (the user's, 2026-11-11). */
	static RingDepths.Depths ringDepths(Properties properties) {
		return ringDepths(new Values(properties));
	}

	private static RingDepths.Depths ringDepths(Values values) {
		int depth = values.count(RING_DEPTH);
		Map<DeviceType, Integer> own = new LinkedHashMap<>();
		for (DeviceType type : DeviceType.values()) {
			String key = ringDepthKey(type);
			if (values.properties.containsKey(key)) {
				own.put(type, values.count(new Setting(key, depth))); // (bad: everyone's)
			}
		}
		return new RingDepths.Depths(depth, own);
	}

	/** A file's values, read setting by setting, and what was wrong with them. */
	private static final class Values {
		final Properties properties;
		final List<String> warnings = new ArrayList<>();

		Values(Properties properties) {
			this.properties = properties;
		}

		private void warn(String warning) {
			warnings.add(warning);
			ModularComputers.LOGGER.warn("{}: {}", FILE_NAME, warning);
		}

		void bad(Setting setting, String what) {
			warn(setting.key() + " should be " + what + ", not \"" + properties.getProperty(setting.key()) + "\"; using " + setting.text());
		}

		/** A number 0 or more, or its default (with a warning) if it isn't. */
		double number(Setting setting, String what) {
			String value = properties.getProperty(setting.key());
			double fallback = ((Number) setting.fallback()).doubleValue();
			if (value == null) {
				return fallback;
			}
			try {
				double number = Double.parseDouble(value.strip());
				if (number >= 0 && Double.isFinite(number)) {
					return number;
				}
			} catch (NumberFormatException e) {
				// warned below
			}
			bad(setting, what);
			return fallback;
		}

		/** A number more than 0, or its default (with a warning) if it isn't. */
		double positive(Setting setting, String what) {
			double number = number(setting, what);
			if (number <= 0) {
				bad(setting, what);
				return ((Number) setting.fallback()).doubleValue();
			}
			return number;
		}

		/** A power cost or rate: running CPUs' ticks, 0 or more. */
		double cost(Setting setting) {
			return number(setting, "a number of running CPU ticks, 0 or more");
		}

		/** A draw: power units a tick, a whole number 0 or more, or its default (with a warning) if it isn't. */
		int draw(Setting setting) {
			return whole(setting, "a whole number of power units a tick, 0 or more");
		}

		/** A whole number, 0 or more, or its default (with a warning) if it isn't. */
		int whole(Setting setting, String what) {
			int fallback = (Integer) setting.fallback();
			double number = number(setting, what);
			if (number != Math.rint(number)) {
				bad(setting, what);
				return fallback;
			}
			return (int) Math.min(Integer.MAX_VALUE, number);
		}

		/** A whole count, 1 or more, or its default (with a warning) if it isn't. */
		int count(Setting setting) {
			String what = "a whole count of 1 or more";
			int fallback = (Integer) setting.fallback();
			double number = number(setting, what);
			if (number < 1 || number != Math.rint(number)) {
				bad(setting, what);
				return fallback;
			}
			return (int) Math.min(Integer.MAX_VALUE, number);
		}

		/** true or false, or its default (with a warning). */
		boolean flag(Setting setting) {
			boolean fallback = (Boolean) setting.fallback();
			String value = properties.getProperty(setting.key());
			if (value == null) {
				return fallback;
			}
			return switch (value.strip()) {
				case "true" -> true;
				case "false" -> false;
				default -> {
					bad(setting, "true or false");
					yield fallback;
				}
			};
		}

		/** A list, separated by commas. */
		List<String> list(Setting setting) {
			return Arrays.stream(properties.getProperty(setting.key(), (String) setting.fallback()).split(",")).map(String::strip)
				.filter(entry -> !entry.isEmpty()).toList();
		}

		/** Ports, separated by commas, or the default (with a warning) if one isn't a number. */
		List<Integer> ports(Setting setting) {
			try {
				return InternetPolicy.ports(list(setting));
			} catch (NumberFormatException e) {
				bad(setting, "port numbers, comma-separated");
				return InternetPolicy.ports(List.of(((String) setting.fallback()).split(",")));
			}
		}

		/** Ports and ranges of them, separated by commas, or the default (with a warning) if one isn't. */
		List<InternetPolicy.PortRange> ranges(Setting setting) {
			try {
				return InternetPolicy.ranges(list(setting));
			} catch (NumberFormatException e) {
				bad(setting, "ports or ranges of them (25600-25699), comma-separated");
				return InternetPolicy.ranges(List.of(((String) setting.fallback()).split(",")));
			}
		}

		/** Warns of every key that's no setting (misspelled, say): it's ignored. */
		void unknown() {
			Set<String> known = settings().stream().map(Setting::key).collect(Collectors.toSet());
			Arrays.stream(DeviceType.values()).map(ModConfig::ringDepthKey).forEach(known::add);
			properties.stringPropertyNames().stream().filter(key -> !known.contains(key)).sorted()
				.forEach(key -> warn(key + " is no setting; ignored"));
		}
	}

	/** One block's settings as the file writes them: its comment, then a line each. */
	private static String text(Block block, List<Setting> settings) {
		StringBuilder text = new StringBuilder(block.comment());
		for (Setting setting : settings) {
			String value = setting.text();
			text.append(setting.key()).append(':').append(value.isEmpty() ? "" : " " + value).append('\n');
		}
		return text.toString();
	}

	/** The file written the first time: every setting at its default, explained. */
	public static String defaults() {
		return "# Modular Computers settings. Edit, then run /modularcomputers reload (or restart the game).\n"
			+ "# A line a setting, key: value; one missing or not understood takes its default.\n" + missing(new Properties());
	}

	/** The settings a file is missing (written by another version), at their defaults, explained under their groups. */
	static String missing(Properties properties) {
		StringBuilder text = new StringBuilder();
		for (Group group : GROUPS) {
			StringBuilder blocks = new StringBuilder();
			for (Block block : group.blocks()) {
				List<Setting> settings = block.settings().stream().filter(setting -> !properties.containsKey(setting.key())).toList();
				if (!settings.isEmpty()) {
					blocks.append('\n').append(text(block, settings));
				}
			}
			if (!blocks.isEmpty()) {
				text.append('\n').append(group.comment()).append(blocks);
			}
		}
		return text.toString();
	}

	private static String format(double number) {
		return number == Math.rint(number) ? Long.toString((long) number) : String.format(Locale.ROOT, "%s", number);
	}
}

package dev.isocommands;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/**
 * On a Linux server, turns this process into the Supervisor before the game loads. The process id, the terminal and
 * the memory limit of whatever started the server stay the same, so start scripts and services keep working.
 */
public final class PreLaunch implements PreLaunchEntrypoint {
	static boolean supported() {
		return FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER
				&& !FabricLoader.getInstance().isDevelopmentEnvironment()
				&& System.getProperty("os.name").equals("Linux");
	}

	@Override
	public void onPreLaunch() {
		if (!supported() || System.getenv(Supervisor.CHILD) != null || !ModInstaller.enabled()) return;
		try {
			String java = Files.readSymbolicLink(Path.of("/proc/self/exe")).toString();
			String[] self = Files.readString(Path.of("/proc/self/cmdline")).split("\0", -1);
			Path jar = FabricLoader.getInstance().getModContainer("isocommands").orElseThrow().getOrigin().getPaths().getFirst();
			Files.createDirectories(ModInstaller.DATA);
			List<String> command = new ArrayList<>(List.of(java, "-Xms8m", "-Xmx32m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
					"-cp", jar.toAbsolutePath().toString(), Supervisor.class.getName(),
					ModInstaller.MODS.toAbsolutePath().toString(), ModInstaller.DATA.toAbsolutePath().toString(), java));
			for (int i = 1; i < self.length - 1; i++) command.add(self[i]); // the last part is empty
			replaceProcess(command);
			Core.LOGGER.warn("Mods from the online list can't be installed here");
		} catch (Throwable e) {
			// The server matters more than installing mods, so it just starts normally.
			Core.LOGGER.warn("Mods from the online list can't be installed here: {}", e.toString());
		}
	}

	/** Only returns if it failed. */
	private static void replaceProcess(List<String> command) throws Throwable {
		Linker linker = Linker.nativeLinker();
		var execv = linker.downcallHandle(linker.defaultLookup().find("execv").orElseThrow(),
				FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
		try (Arena arena = Arena.ofConfined()) {
			MemorySegment arguments = arena.allocate(ValueLayout.ADDRESS, command.size() + 1); // ends with a null
			for (int i = 0; i < command.size(); i++) {
				arguments.setAtIndex(ValueLayout.ADDRESS, i, arena.allocateFrom(command.get(i)));
			}
			int ignored = (int) execv.invokeExact(arguments.getAtIndex(ValueLayout.ADDRESS, 0), arguments);
		}
	}
}

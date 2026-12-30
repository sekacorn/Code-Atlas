package com.codeatlas.cli;

import com.codeatlas.model.SafeText;
import com.codeatlas.scanner.ScanOptions;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;

/**
 * Root command for the Code Atlas CLI.
 *
 * <p>Offline by design: everything runs locally with no network access and no
 * administrator privileges. {@code atlas scan <repo>} builds the software model,
 * runs the analysis and writes reports.
 */
@Command(name = "atlas",
        mixinStandardHelpOptions = true,
        versionProvider = ToolVersion.class,
        description = "Offline software intelligence and static analysis.",
        subcommands = {ScanCommand.class, LineageCommand.class, ToolCommand.class,
                OrientCommand.class, SummarizeCommand.class, InvestigateCommand.class,
                GraphCommand.class, OnboardCommand.class, ServeCommand.class})
public final class AtlasCli implements Runnable {

    @Option(names = "--hardened", scope = ScopeType.INHERIT,
            description = "Disable listeners and apply conservative resource limits.")
    private boolean hardenedOption;

    @Spec
    private CommandSpec spec;

    /** The option or the computer asks for it. No option turns off what the computer asks for. */
    boolean hardened() {
        return hardenedOption || configuredHardenedMode();
    }

    /** Where every command that scans gets its limits. */
    static ScanOptions.Builder scanOptions(AtlasCli parent) {
        return parent != null && parent.hardened() ? ScanOptions.hardened() : ScanOptions.builder();
    }

    @Override
    public void run() {
        // No subcommand: show usage.
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    public static void main(String[] args) {
        // Keep SLF4J-simple quiet unless the user asks otherwise.
        if (System.getProperty("org.slf4j.simpleLogger.defaultLogLevel") == null) {
            System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn");
        }
        // Only the help uses the original streams, because it can have colors.
        CommandLine cli = new CommandLine(new AtlasCli())
                .setOut(new PrintWriter(System.out, true))
                .setErr(new PrintWriter(System.err, true));
        System.setOut(new SafePrintStream(System.out));
        System.setErr(new SafePrintStream(System.err));
        cli.setExecutionExceptionHandler((error, command, result) -> {
            error.printStackTrace(System.err);
            return command.getCommandSpec().exitCodeOnExecutionException();
        });
        cli.setParameterExceptionHandler((error, arguments) -> {
            CommandLine command = error.getCommandLine();
            PrintWriter err = command.getErr();
            err.println(command.getColorScheme().errorText(SafeText.block(error.getMessage())));
            if (!CommandLine.UnmatchedArgumentException.printSuggestions(error, err)) {
                command.usage(err, command.getColorScheme());
            }
            return command.getCommandSpec().exitCodeOnInvalidInput();
        });
        System.exit(cli.execute(args));
    }

    private static boolean configuredHardenedMode() {
        return Boolean.getBoolean("codeatlas.hardened")
                || "true".equalsIgnoreCase(System.getenv("ATLAS_HARDENED"))
                || "1".equals(System.getenv("ATLAS_HARDENED"));
    }
}

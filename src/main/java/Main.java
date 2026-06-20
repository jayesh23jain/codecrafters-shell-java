import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintWriter;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;
import java.util.regex.Pattern;

public class Main {
    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);
        Path currentDirectory = Path.of("").toAbsolutePath().normalize();
        List<BackgroundJob> backgroundJobs = new ArrayList<>();

        while (true) {
            reapBackgroundJobs(backgroundJobs, false);
            System.out.print("$ ");
            System.out.flush();

            if (!scanner.hasNextLine()) {
                break;
            }

            String commandLine = scanner.nextLine();
            List<ParsedArgument> parsedArguments = parseArguments(commandLine);

            if (parsedArguments.isEmpty()) {
                continue;
            }

            ParsedArgument lastArgument = parsedArguments.get(parsedArguments.size() - 1);
            boolean runInBackground = parsedArguments.size() > 1
                    && lastArgument.value.equals("&")
                    && !lastArgument.quoted;

            if (runInBackground) {
                parsedArguments.remove(parsedArguments.size() - 1);
            }

            ErrorRedirection errorRedirection = extractErrorRedirection(
                    parsedArguments, currentDirectory);
            OutputRedirection outputRedirection = extractOutputRedirection(
                    parsedArguments, currentDirectory);

            if (parsedArguments.isEmpty()) {
                continue;
            }

            List<List<ParsedArgument>> pipeline = splitPipeline(parsedArguments);

            if (pipeline.size() > 1) {
                if (pipeline.stream().anyMatch(List::isEmpty)) {
                    System.out.println("syntax error near unexpected token `|'");
                } else {
                    executePipeline(pipeline, currentDirectory,
                            outputRedirection, errorRedirection);
                }
                continue;
            }

            String command = parsedArguments.get(0).value;
            List<String> arguments = parsedArguments.stream()
                    .skip(1)
                    .map(argument -> argument.value)
                    .toList();

            if (command.equals("exit")) {
                break;
            }

            PrintStream commandOutput = System.out;
            PrintStream commandError = System.err;
            if (outputRedirection != null && isBuiltin(command)) {
                commandOutput = new PrintStream(
                        openRedirectedStream(outputRedirection.path,
                                outputRedirection.append),
                        true, StandardCharsets.UTF_8);
            }
            if (errorRedirection != null && isBuiltin(command)) {
                commandError = new PrintStream(
                        openRedirectedStream(errorRedirection.path,
                                errorRedirection.append),
                        true, StandardCharsets.UTF_8);
            }

            if (command.equals("echo")) {
                commandOutput.println(String.join(" ", arguments));
            } else if (command.equals("jobs")) {
                reapBackgroundJobs(backgroundJobs, true);
            } else if (command.equals("pwd")) {
                commandOutput.println(currentDirectory);
            } else if (command.equals("cd") && !arguments.isEmpty()) {
                String directory = arguments.get(0);
                String resolvedDirectory = directory.equals("~")
                        && !parsedArguments.get(1).quoted
                        ? System.getenv("HOME")
                        : directory;
                Path requestedDirectory = resolvedDirectory == null
                        ? Path.of(directory)
                        : Path.of(resolvedDirectory);
                Path targetDirectory = requestedDirectory.isAbsolute()
                        ? requestedDirectory.normalize()
                        : currentDirectory.resolve(requestedDirectory).normalize();

                if (Files.isDirectory(targetDirectory)) {
                    currentDirectory = targetDirectory.toAbsolutePath().normalize();
                } else {
                    commandError.println("cd: " + directory + ": No such file or directory");
                }
            } else if (command.equals("type") && !arguments.isEmpty()) {
                String commandName = arguments.get(0);

                if (commandName.equals("echo")
                        || commandName.equals("exit")
                        || commandName.equals("type")
                        || commandName.equals("pwd")
                        || commandName.equals("cd")
                        || commandName.equals("jobs")) {
                    commandOutput.println(commandName + " is a shell builtin");
                } else {
                    Path executable = findExecutable(commandName);

                    if (executable != null) {
                        commandOutput.println(commandName + " is " + executable);
                    } else {
                        commandOutput.println(commandName + ": not found");
                    }
                }
            } else {
                Path executable = findExecutable(command);

                if (executable == null) {
                    PrintStream destination = errorRedirection == null
                            ? System.err
                            : new PrintStream(openRedirectedStream(
                                    errorRedirection.path, errorRedirection.append),
                                    true, StandardCharsets.UTF_8);
                    destination.println(command + ": command not found");
                    if (destination != System.err) {
                        destination.close();
                    }
                    if (outputRedirection != null) {
                        openRedirectedStream(outputRedirection.path,
                                outputRedirection.append).close();
                    }
                } else {
                    List<String> commandParts = new ArrayList<>();
                    commandParts.add(command);
                    commandParts.addAll(arguments);
                    ProcessBuilder builder = new ProcessBuilder(commandParts)
                            .directory(currentDirectory.toFile())
                            .redirectInput(ProcessBuilder.Redirect.INHERIT);
                    builder.redirectError(errorRedirection == null
                            ? ProcessBuilder.Redirect.INHERIT
                            : errorRedirection.append
                                    ? ProcessBuilder.Redirect.appendTo(
                                            errorRedirection.path.toFile())
                                    : ProcessBuilder.Redirect.to(
                                            errorRedirection.path.toFile()));
                    builder.redirectOutput(outputRedirection == null
                            ? ProcessBuilder.Redirect.INHERIT
                            : outputRedirection.append
                                    ? ProcessBuilder.Redirect.appendTo(
                                            outputRedirection.path.toFile())
                                    : ProcessBuilder.Redirect.to(
                                            outputRedirection.path.toFile()));
                    Process process = builder.start();

                    if (runInBackground) {
                        int jobNumber = backgroundJobs.stream()
                                .mapToInt(job -> job.number)
                                .max()
                                .orElse(0) + 1;
                        backgroundJobs.add(new BackgroundJob(
                                jobNumber, process, commandLine.trim()));
                        System.out.println("[" + jobNumber + "] " + process.pid());
                    } else {
                        process.waitFor();
                    }
                }
            }

            if (commandOutput != System.out) {
                commandOutput.close();
            }
            if (commandError != System.err) {
                commandError.close();
            }
        }
    }

    private static OutputRedirection extractOutputRedirection(
            List<ParsedArgument> arguments,
            Path currentDirectory) {
        for (int i = 0; i < arguments.size(); i++) {
            ParsedArgument argument = arguments.get(i);
            if ((argument.value.equals(">")
                    || argument.value.equals("1>")
                    || argument.value.equals(">>")
                    || argument.value.equals("1>>"))
                    && !argument.quoted) {
                if (i + 1 >= arguments.size()) {
                    System.out.println("syntax error near unexpected token `newline'");
                    arguments.clear();
                    return null;
                }

                Path requestedPath = Path.of(arguments.get(i + 1).value);
                Path path = requestedPath.isAbsolute()
                        ? requestedPath.normalize()
                        : currentDirectory.resolve(requestedPath).normalize();
                arguments.subList(i, i + 2).clear();
                return new OutputRedirection(path, argument.value.endsWith(">>"));
            }
        }

        return null;
    }

    private static ErrorRedirection extractErrorRedirection(
            List<ParsedArgument> arguments,
            Path currentDirectory) {
        for (int i = 0; i < arguments.size(); i++) {
            ParsedArgument argument = arguments.get(i);
            boolean combinedOperator = (argument.value.equals("2>")
                    || argument.value.equals("2>>")) && !argument.quoted;
            boolean splitOperator = argument.value.equals("2")
                    && !argument.quoted
                    && i + 1 < arguments.size()
                    && arguments.get(i + 1).value.equals(">")
                    && !arguments.get(i + 1).quoted;

            if (combinedOperator || splitOperator) {
                int targetIndex = i + (splitOperator ? 2 : 1);
                if (targetIndex >= arguments.size()) {
                    System.out.println("syntax error near unexpected token `newline'");
                    arguments.clear();
                    return null;
                }

                Path requestedPath = Path.of(arguments.get(targetIndex).value);
                Path path = requestedPath.isAbsolute()
                        ? requestedPath.normalize()
                        : currentDirectory.resolve(requestedPath).normalize();
                arguments.subList(i, targetIndex + 1).clear();
                return new ErrorRedirection(path, argument.value.endsWith(">>"));
            }
        }

        return null;
    }

    private static OutputStream openRedirectedStream(Path path, boolean append)
            throws IOException {
        if (append) {
            return Files.newOutputStream(path,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND);
        }

        return Files.newOutputStream(path,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING);
    }

    private static List<List<ParsedArgument>> splitPipeline(
            List<ParsedArgument> arguments) {
        List<List<ParsedArgument>> pipeline = new ArrayList<>();
        List<ParsedArgument> command = new ArrayList<>();

        for (ParsedArgument argument : arguments) {
            if (argument.value.equals("|") && !argument.quoted) {
                pipeline.add(command);
                command = new ArrayList<>();
            } else {
                command.add(argument);
            }
        }

        pipeline.add(command);
        return pipeline;
    }

    private static void executePipeline(
            List<List<ParsedArgument>> pipeline,
            Path currentDirectory,
            OutputRedirection outputRedirection,
            ErrorRedirection errorRedirection) throws Exception {
        boolean allExternal = pipeline.stream()
                .map(command -> command.get(0).value)
                .noneMatch(Main::isBuiltin);

        if (allExternal) {
            executeExternalPipeline(pipeline, currentDirectory,
                    outputRedirection, errorRedirection);
            return;
        }

        int connectionCount = pipeline.size() - 1;
        List<PipedInputStream> inputs = new ArrayList<>();
        List<PipedOutputStream> outputs = new ArrayList<>();

        for (int i = 0; i < connectionCount; i++) {
            PipedInputStream input = new PipedInputStream(64 * 1024);
            inputs.add(input);
            outputs.add(new PipedOutputStream(input));
        }

        List<Thread> stages = new ArrayList<>();

        for (int i = 0; i < pipeline.size(); i++) {
            int stageIndex = i;
            Thread stage = new Thread(() -> {
                InputStream input = stageIndex == 0 ? null : inputs.get(stageIndex - 1);
                OutputStream output;
                try {
                    output = stageIndex == pipeline.size() - 1
                            ? outputRedirection == null
                                    ? System.out
                                    : openRedirectedStream(outputRedirection.path,
                                            outputRedirection.append)
                            : outputs.get(stageIndex);
                } catch (IOException exception) {
                    System.err.println(exception.getMessage());
                    return;
                }

                try {
                    runPipelineStage(
                            pipeline.get(stageIndex), input, output,
                            stageIndex == 0,
                            stageIndex == pipeline.size() - 1
                                    && outputRedirection == null,
                            stageIndex == pipeline.size() - 1
                                    && errorRedirection != null
                                    ? errorRedirection
                                    : null,
                            currentDirectory);
                } catch (Exception exception) {
                    System.err.println(exception.getMessage());
                } finally {
                    if (input != null) {
                        try {
                            input.close();
                        } catch (IOException ignored) {
                        }
                    }
                    if (output != System.out) {
                        try {
                            output.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            });
            stages.add(stage);
            stage.start();
        }

        for (Thread stage : stages) {
            stage.join();
        }
    }

    private static void executeExternalPipeline(
            List<List<ParsedArgument>> pipeline,
            Path currentDirectory,
            OutputRedirection outputRedirection,
            ErrorRedirection errorRedirection) throws Exception {
        List<ProcessBuilder> builders = new ArrayList<>();

        for (int i = 0; i < pipeline.size(); i++) {
            List<String> command = pipeline.get(i).stream()
                    .map(argument -> argument.value)
                    .toList();

            if (findExecutable(command.get(0)) == null) {
                System.out.println(command.get(0) + ": command not found");
                return;
            }

            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(currentDirectory.toFile());
            builder.redirectError(i == pipeline.size() - 1 && errorRedirection != null
                    ? errorRedirection.append
                            ? ProcessBuilder.Redirect.appendTo(
                                    errorRedirection.path.toFile())
                            : ProcessBuilder.Redirect.to(
                                    errorRedirection.path.toFile())
                    : ProcessBuilder.Redirect.INHERIT);
            if (i == 0) {
                builder.redirectInput(ProcessBuilder.Redirect.INHERIT);
            }
            if (i == pipeline.size() - 1) {
                builder.redirectOutput(outputRedirection == null
                        ? ProcessBuilder.Redirect.INHERIT
                        : outputRedirection.append
                                ? ProcessBuilder.Redirect.appendTo(
                                        outputRedirection.path.toFile())
                                : ProcessBuilder.Redirect.to(
                                        outputRedirection.path.toFile()));
            }
            builders.add(builder);
        }

        List<Process> processes = ProcessBuilder.startPipeline(builders);
        for (Process process : processes) {
            process.waitFor();
        }
    }

    private static void runPipelineStage(
            List<ParsedArgument> parsedArguments,
            InputStream input,
            OutputStream output,
            boolean first,
            boolean last,
            ErrorRedirection errorRedirection,
            Path currentDirectory) throws Exception {
        List<String> arguments = parsedArguments.stream()
                .map(argument -> argument.value)
                .toList();
        String command = arguments.get(0);

        if (isBuiltin(command)) {
            if (errorRedirection != null) {
                openRedirectedStream(errorRedirection.path,
                        errorRedirection.append).close();
            }
            runPipelineBuiltin(command, arguments.subList(1, arguments.size()),
                    output, currentDirectory);
            return;
        }

        if (findExecutable(command) == null) {
            new PrintWriter(output, true, StandardCharsets.UTF_8)
                    .println(command + ": command not found");
            return;
        }

        ProcessBuilder builder = new ProcessBuilder(arguments)
                .directory(currentDirectory.toFile());
        builder.redirectError(errorRedirection == null
                ? ProcessBuilder.Redirect.INHERIT
                : errorRedirection.append
                        ? ProcessBuilder.Redirect.appendTo(
                                errorRedirection.path.toFile())
                        : ProcessBuilder.Redirect.to(
                                errorRedirection.path.toFile()));
        if (first) {
            builder.redirectInput(ProcessBuilder.Redirect.INHERIT);
        }
        if (last) {
            builder.redirectOutput(ProcessBuilder.Redirect.INHERIT);
        }

        Process process = builder.start();
        Thread inputPump = null;
        if (!first) {
            inputPump = new Thread(() -> {
                try (OutputStream processInput = process.getOutputStream()) {
                    input.transferTo(processInput);
                } catch (IOException ignored) {
                }
            });
            inputPump.start();
        }

        if (!last) {
            try {
                process.getInputStream().transferTo(output);
            } catch (IOException ignored) {
                process.getInputStream().close();
            }
        }

        process.waitFor();
        if (inputPump != null) {
            inputPump.join();
        }
    }

    private static boolean isBuiltin(String command) {
        return command.equals("echo")
                || command.equals("exit")
                || command.equals("type")
                || command.equals("pwd")
                || command.equals("cd")
                || command.equals("jobs");
    }

    private static void runPipelineBuiltin(
            String command,
            List<String> arguments,
            OutputStream output,
            Path currentDirectory) {
        PrintWriter writer = new PrintWriter(output, true, StandardCharsets.UTF_8);

        if (command.equals("echo")) {
            writer.println(String.join(" ", arguments));
        } else if (command.equals("pwd")) {
            writer.println(currentDirectory);
        } else if (command.equals("type") && !arguments.isEmpty()) {
            String commandName = arguments.get(0);
            if (isBuiltin(commandName)) {
                writer.println(commandName + " is a shell builtin");
            } else {
                Path executable = findExecutable(commandName);
                writer.println(executable == null
                        ? commandName + ": not found"
                        : commandName + " is " + executable);
            }
        }
    }

    private static void reapBackgroundJobs(
            List<BackgroundJob> backgroundJobs, boolean includeRunning)
            throws InterruptedException {
        List<BackgroundJob> completedJobs = new ArrayList<>();

        for (int i = 0; i < backgroundJobs.size(); i++) {
            BackgroundJob job = backgroundJobs.get(i);
            boolean running = job.process.isAlive();

            if (running && !includeRunning) {
                continue;
            }

            char marker = i == backgroundJobs.size() - 1
                    ? '+'
                    : i == backgroundJobs.size() - 2 ? '-' : ' ';
            String status = running ? "Running" : "Done";
            String displayedCommand = running
                    ? job.commandLine
                    : job.commandLine.replaceFirst("\\s*&\\s*$", "");
            System.out.printf("[%d]%c  %-24s%s%n",
                    job.number, marker, status, displayedCommand);

            if (!running) {
                job.process.waitFor();
                completedJobs.add(job);
            }
        }

        backgroundJobs.removeAll(completedJobs);
    }

    private static List<ParsedArgument> parseArguments(String input) {
        List<ParsedArgument> arguments = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;
        boolean tokenStarted = false;
        boolean tokenQuoted = false;

        for (int i = 0; i < input.length(); i++) {
            char character = input.charAt(i);

            if (character == '\\' && !inSingleQuotes && !inDoubleQuotes) {
                if (i + 1 < input.length()) {
                    current.append(input.charAt(++i));
                } else {
                    current.append(character);
                }
                tokenStarted = true;
                tokenQuoted = true;
            } else if (character == '\\' && inDoubleQuotes) {
                if (i + 1 < input.length()
                        && (input.charAt(i + 1) == '"' || input.charAt(i + 1) == '\\')) {
                    current.append(input.charAt(++i));
                } else {
                    current.append(character);
                }
                tokenStarted = true;
                tokenQuoted = true;
            } else if (character == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes;
                tokenStarted = true;
                tokenQuoted = true;
            } else if (character == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes;
                tokenStarted = true;
                tokenQuoted = true;
            } else if (Character.isWhitespace(character)
                    && !inSingleQuotes
                    && !inDoubleQuotes) {
                if (tokenStarted) {
                    arguments.add(new ParsedArgument(current.toString(), tokenQuoted));
                    current.setLength(0);
                    tokenStarted = false;
                    tokenQuoted = false;
                }
            } else if (character == '|' && !inSingleQuotes && !inDoubleQuotes) {
                if (tokenStarted) {
                    arguments.add(new ParsedArgument(current.toString(), tokenQuoted));
                    current.setLength(0);
                    tokenStarted = false;
                    tokenQuoted = false;
                }
                arguments.add(new ParsedArgument("|", false));
            } else if (character == '>' && !inSingleQuotes && !inDoubleQuotes) {
                boolean append = i + 1 < input.length() && input.charAt(i + 1) == '>';
                if (append) {
                    i++;
                }
                String redirectOperator = append ? ">>" : ">";

                if (tokenStarted
                        && (current.toString().equals("1")
                                || current.toString().equals("2"))
                        && !tokenQuoted) {
                    String operator = current + redirectOperator;
                    current.setLength(0);
                    tokenStarted = false;
                    arguments.add(new ParsedArgument(operator, false));
                } else {
                    if (tokenStarted) {
                        arguments.add(new ParsedArgument(current.toString(), tokenQuoted));
                        current.setLength(0);
                        tokenStarted = false;
                        tokenQuoted = false;
                    }
                    arguments.add(new ParsedArgument(redirectOperator, false));
                }
            } else {
                current.append(character);
                tokenStarted = true;
            }
        }

        if (tokenStarted) {
            arguments.add(new ParsedArgument(current.toString(), tokenQuoted));
        }

        return arguments;
    }

    private static class ParsedArgument {
        private final String value;
        private final boolean quoted;

        private ParsedArgument(String value, boolean quoted) {
            this.value = value;
            this.quoted = quoted;
        }
    }

    private static class OutputRedirection {
        private final Path path;
        private final boolean append;

        private OutputRedirection(Path path, boolean append) {
            this.path = path;
            this.append = append;
        }
    }

    private static class ErrorRedirection {
        private final Path path;
        private final boolean append;

        private ErrorRedirection(Path path, boolean append) {
            this.path = path;
            this.append = append;
        }
    }

    private static class BackgroundJob {
        private final int number;
        private final Process process;
        private final String commandLine;

        private BackgroundJob(int number, Process process, String commandLine) {
            this.number = number;
            this.process = process;
            this.commandLine = commandLine;
        }
    }

    private static Path findExecutable(String commandName) {
        String pathValue = System.getenv("PATH");

        if (pathValue == null) {
            return null;
        }

        String[] directories = pathValue.split(
            
                Pattern.quote(File.pathSeparator), -1);

        for (String directory : directories) {
            Path candidate = Path.of(directory).resolve(commandName);

            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        }

        return null;
    }
}

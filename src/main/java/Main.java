import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Scanner;
import java.util.regex.Pattern;

public class Main {
    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);
        Path currentDirectory = Path.of("").toAbsolutePath().normalize();

        while (true) {
            System.out.print("$ ");
            System.out.flush();

            if (!scanner.hasNextLine()) {
                break;
            }

            String command = scanner.nextLine();
            if (command.equals("exit")) {
                break;
            }

            if (command.equals("echo")) {
                System.out.println();
            } else if (command.startsWith("echo ")) {
                System.out.println(command.substring(5));
            } else if (command.equals("pwd")) {
                System.out.println(currentDirectory);
            } else if (command.startsWith("cd ")) {
                String directory = command.substring(3).trim();
                String resolvedDirectory = directory.equals("~")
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
                    System.out.println("cd: " + directory + ": No such file or directory");
                }
            } else if (command.startsWith("type ")) {
                String commandName = command.substring(5).trim();

                if (commandName.equals("echo")
                        || commandName.equals("exit")
                        || commandName.equals("type")
                        || commandName.equals("pwd")
                        || commandName.equals("cd")) {
                    System.out.println(commandName + " is a shell builtin");
                } else {
                    Path executable = findExecutable(commandName);

                    if (executable != null) {
                        System.out.println(commandName + " is " + executable);
                    } else {
                        System.out.println(commandName + ": not found");
                    }
                }
            } else {
                String trimmedCommand = command.trim();

                if (trimmedCommand.isEmpty()) {
                    continue;
                }

                String[] commandParts = trimmedCommand.split("\\s+");
                String commandName = commandParts[0];
                Path executable = findExecutable(commandName);

                if (executable == null) {
                    System.out.println(commandName + ": command not found");
                } else {
                    Process process = new ProcessBuilder(commandParts)
                            .directory(currentDirectory.toFile())
                            .inheritIO()
                            .start();
                    process.waitFor();
                }
            }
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

import java.util.Scanner;

public class Main {
    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);

        while (true) {
            System.out.print("$ ");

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
            } else if (command.startsWith("type ")) {
                String commandName = command.substring(5).trim();

                if (commandName.equals("echo")
                        || commandName.equals("exit")
                        || commandName.equals("type")) {
                    System.out.println(commandName + " is a shell builtin");
                } else {
                    System.out.println(commandName + ": not found");
                }
            } else {
                System.out.println(command + ": command not found");
            }
        }
    }
}

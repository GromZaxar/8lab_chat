package ru.example.chat.server;

import ru.example.network.TCPConnection;
import ru.example.network.TCPConnectionListener;

import java.io.*;
import java.net.ServerSocket;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class ChatServer implements TCPConnectionListener {

    private static final int PORT = 8189;
    private static final String COMMANDS_INFO =
            "Доступные команды:\n" +
                    "/help - показать это сообщение\n" +
                    "/list - список участников чата\n" +
                    "/nick <новый_ник> - изменить никнейм\n" +
                    "/pm <ник> <сообщение> - личное сообщение\n" +
                    "/time - текущее время сервера\n" +
                    "/exit или /quit - выход из чата";

    private final Map<TCPConnection, String> connections = new ConcurrentHashMap<>();
    private final Map<String, TCPConnection> nickToConnection = new ConcurrentHashMap<>();
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("HH:mm:ss");
    private final List<String> chatHistory = new ArrayList<>();
    private static final int MAX_HISTORY = 100;
    private boolean isRunning = true;

    public static void main(String[] args) {
        new ChatServer();
    }

    private ChatServer() {
        System.out.println("=== Сервер чата запущен ===");
        System.out.println("Порт: " + PORT);
        System.out.println("Для остановки сервера введите 'stop' в консоли");

        // Поток для чтения команд админа из консоли
        Thread consoleThread = new Thread(() -> {
            try (BufferedReader consoleReader = new BufferedReader(new InputStreamReader(System.in))) {
                while (isRunning) {
                    String command = consoleReader.readLine();
                    if ("stop".equalsIgnoreCase(command)) {
                        System.out.println("Остановка сервера...");
                        isRunning = false;
                        System.exit(0);
                    } else if ("list".equalsIgnoreCase(command)) {
                        System.out.println("Подключенные клиенты: " + connections.size());
                        connections.forEach((conn, nick) ->
                                System.out.println("  " + nick + " (" + conn + ")"));
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
        consoleThread.setDaemon(true);
        consoleThread.start();

        // Загрузка истории чата из файла
        loadChatHistory();

        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("Ожидание подключений...");

            while (isRunning) {
                try {
                    new TCPConnection(this, serverSocket.accept());
                } catch (IOException e) {
                    System.out.println("Ошибка подключения: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            System.err.println("Ошибка сервера: " + e.getMessage());
        }
    }

    @Override
    public synchronized void onConnectionReady(TCPConnection tcpConnection) {
        String defaultNick = "Гость_" + (connections.size() + 1);
        connections.put(tcpConnection, defaultNick);
        nickToConnection.put(defaultNick, tcpConnection);

        String welcomeMsg = "Добро пожаловать в чат! Ваш ник: " + defaultNick +
                "\n" + COMMANDS_INFO +
                "\nПоследние сообщения из истории чата:";
        tcpConnection.sendString(welcomeMsg);

        // Отправляем последние сообщения из истории
        sendHistoryToClient(tcpConnection);

        String connectMsg = formatTime() + " " + defaultNick + " подключился к чату";
        System.out.println(connectMsg);
        sendToAllConnections(connectMsg, null);
        addToHistory(connectMsg);
    }

    @Override
    public synchronized void onReceiveString(TCPConnection tcpConnection, String value) {
        if (value == null || value.trim().isEmpty()) return;

        String nick = connections.get(tcpConnection);
        System.out.println("[" + nick + "]: " + value);

        // Обработка команд
        if (value.startsWith("/")) {
            handleCommand(tcpConnection, nick, value.trim());
            return;
        }

        // Обычное сообщение
        String formattedMsg = formatTime() + " [" + nick + "]: " + value;
        sendToAllConnections(formattedMsg, tcpConnection);
        addToHistory(formattedMsg);
    }

    private void handleCommand(TCPConnection tcpConnection, String nick, String command) {
        String[] parts = command.split("\\s+", 3);
        String cmd = parts[0].toLowerCase();

        switch (cmd) {
            case "/help":
                tcpConnection.sendString(COMMANDS_INFO);
                break;

            case "/list":
                StringBuilder userList = new StringBuilder("Участники чата (" + connections.size() + "):\n");
                connections.values().forEach(user -> userList.append("  • ").append(user).append("\n"));
                tcpConnection.sendString(userList.toString());
                break;

            case "/nick":
                if (parts.length < 2) {
                    tcpConnection.sendString("Использование: /nick <новый_ник>");
                    return;
                }
                String newNick = parts[1];
                if (nickToConnection.containsKey(newNick)) {
                    tcpConnection.sendString("Ник '" + newNick + "' уже занят");
                    return;
                }
                if (newNick.length() < 3 || newNick.length() > 20) {
                    tcpConnection.sendString("Ник должен быть от 3 до 20 символов");
                    return;
                }

                // Меняем ник
                nickToConnection.remove(nick);
                connections.put(tcpConnection, newNick);
                nickToConnection.put(newNick, tcpConnection);

                String nickChangeMsg = formatTime() + " " + nick + " сменил ник на " + newNick;
                sendToAllConnections(nickChangeMsg, null);
                addToHistory(nickChangeMsg);
                tcpConnection.sendString("Ваш ник изменен на: " + newNick);
                break;

            case "/pm":
                if (parts.length < 3) {
                    tcpConnection.sendString("Использование: /pm <ник> <сообщение>");
                    return;
                }
                String targetNick = parts[1];
                String pmMessage = parts[2];

                TCPConnection targetConnection = nickToConnection.get(targetNick);
                if (targetConnection == null) {
                    tcpConnection.sendString("Пользователь '" + targetNick + "' не найден");
                    return;
                }

                String pmToSender = formatTime() + " [Лично для " + targetNick + "]: " + pmMessage;
                String pmToReceiver = formatTime() + " [Лично от " + nick + "]: " + pmMessage;

                tcpConnection.sendString(pmToSender);
                targetConnection.sendString(pmToReceiver);
                break;

            case "/time":
                tcpConnection.sendString("Время сервера: " + formatTime());
                break;

            case "/exit":
            case "/quit":
                tcpConnection.sendString("До свидания!");
                disconnectClient(tcpConnection, nick);
                break;

            default:
                tcpConnection.sendString("Неизвестная команда. Введите /help для списка команд");
        }
    }

    @Override
    public synchronized void onDisconnect(TCPConnection tcpConnection) {
        String nick = connections.get(tcpConnection);
        if (nick != null) {
            disconnectClient(tcpConnection, nick);
        }
    }

    private void disconnectClient(TCPConnection tcpConnection, String nick) {
        connections.remove(tcpConnection);
        nickToConnection.remove(nick);

        String disconnectMsg = formatTime() + " " + nick + " покинул чат";
        System.out.println(disconnectMsg);
        sendToAllConnections(disconnectMsg, null);
        addToHistory(disconnectMsg);

        // Сохраняем историю при каждом отключении
        saveChatHistory();
    }

    @Override
    public void onException(TCPConnection tcpConnection, IOException e) {
        System.err.println("Ошибка соединения: " + e.getMessage());
        String nick = connections.get(tcpConnection);
        if (nick != null) {
            disconnectClient(tcpConnection, nick);
        }
    }

    private void sendToAllConnections(String message, TCPConnection exclude) {
        System.out.println(message);
        for (Map.Entry<TCPConnection, String> entry : connections.entrySet()) {
            if (!entry.getKey().equals(exclude)) {
                entry.getKey().sendString(message);
            }
        }
    }

    private void sendHistoryToClient(TCPConnection tcpConnection) {
        int start = Math.max(0, chatHistory.size() - 10); // Последние 10 сообщений
        for (int i = start; i < chatHistory.size(); i++) {
            tcpConnection.sendString(chatHistory.get(i));
        }
    }

    private void addToHistory(String message) {
        chatHistory.add(message);
        if (chatHistory.size() > MAX_HISTORY) {
            chatHistory.remove(0);
        }
    }

    private void saveChatHistory() {
        try (PrintWriter writer = new PrintWriter(new FileWriter("chat_history.txt", true))) {
            writer.println("=== Сессия " + new Date() + " ===");
            for (String msg : chatHistory) {
                writer.println(msg);
            }
            writer.println();
        } catch (IOException e) {
            System.err.println("Ошибка сохранения истории: " + e.getMessage());
        }
    }

    private void loadChatHistory() {
        File historyFile = new File("chat_history.txt");
        if (historyFile.exists()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(historyFile))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("===")) { // Пропускаем заголовки сессий
                        chatHistory.add(line);
                    }
                }
                // Оставляем только последние MAX_HISTORY сообщений
                if (chatHistory.size() > MAX_HISTORY) {
                    chatHistory.subList(0, chatHistory.size() - MAX_HISTORY).clear();
                }
                System.out.println("Загружено " + chatHistory.size() + " сообщений из истории");
            } catch (IOException e) {
                System.err.println("Ошибка загрузки истории: " + e.getMessage());
            }
        }
    }

    private String formatTime() {
        return "[" + dateFormat.format(new Date()) + "]";
    }
}
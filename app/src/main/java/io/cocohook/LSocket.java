package io.cocohook;

import java.io.*;
import java.net.*;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public class LSocket {
    private ServerSocket serverSocket;
    private final List<ClientHandler> clients = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> messageCallback;
    private Thread acceptThread;
    private Thread pingThread;
    private volatile boolean running = false;

    public void startServer(int port) throws IOException {
        running = true;

        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));

        acceptThread = new Thread(this::acceptLoop);
        acceptThread.start();

        pingThread = new Thread(this::pingLoop);
        pingThread.start();
    }

    private void pingLoop() {
        while (running) {
            broadcast("PING");
            try {
                //noinspection BusyWait
                Thread.sleep(5000);
            } catch (InterruptedException ignored) {
            }
        }
    }


    private void acceptLoop() {
        try {
            while (running) {
                Socket socket = serverSocket.accept();
                ClientHandler handler = new ClientHandler(socket);
                clients.add(handler);
                new Thread(handler).start();
            }
        } catch (IOException e) {
            if (running) {
                //noinspection CallToPrintStackTrace
                e.printStackTrace();
            }
        }
    }

    public void stopServer() throws IOException {
        running = false;

        for (ClientHandler c : clients) c.close();
        clients.clear();

        if (serverSocket != null && !serverSocket.isClosed()) {
            serverSocket.close();
        }

        try {
            if (acceptThread != null) acceptThread.join();
        } catch (InterruptedException ignored) {
        }

        try {
            if (pingThread != null) pingThread.join();
        } catch (InterruptedException ignored) {
        }
    }


    public void setMessageCallback(Consumer<String> callback) {
        this.messageCallback = callback;
    }

    public void broadcast(String message) {
        for (ClientHandler c : clients) {
            c.send(message+"\n");
        }
    }

    private class ClientHandler implements Runnable {
        private final Socket socket;
        private BufferedReader reader;
        private BufferedWriter writer;

        public ClientHandler(Socket socket) {
            this.socket = socket;
            try {
                reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream()));
            } catch (IOException e) {
                //noinspection CallToPrintStackTrace
                e.printStackTrace();
            }
        }

        @Override
        public void run() {
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.equals("PING")) continue;
                    Consumer<String> callback = messageCallback;
                    if (callback != null) callback.accept(line);
                }
            } catch (IOException ignored) {
            } finally {
                close();
                clients.remove(this);
            }
        }

        public void send(String msg) {
            try {
                writer.write(msg);
                writer.flush();
            } catch (IOException e) {
                close();
            }
        }

        public void close() {
            try {
                if (socket != null) socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}

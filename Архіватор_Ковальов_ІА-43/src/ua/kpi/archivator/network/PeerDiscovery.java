package ua.kpi.archivator.network;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class PeerDiscovery {
    static final int PORT = 40543;
    private static final int PACKET_SIZE = 192;
    private static final String QUERY = "ARCHIVATOR-FIND-1 ";
    private static final String REPLY = "ARCHIVATOR-READY-1 ";

    public record Endpoint(String host, int port) {
        public Endpoint {
            if (!host.matches("[A-Za-z0-9.\\-]{1,253}") || port < 1024 || port > 65535)
                throw new IllegalArgumentException("Вставте адресу одержувача у вигляді IP:порт.");
        }

        public static Endpoint parse(String value) {
            String address = value.trim();
            int colon = address.indexOf(':');
            if (colon < 1) throw new IllegalArgumentException("Вставте адресу одержувача у вигляді IP:порт.");
            try {
                return new Endpoint(address.substring(0, colon), Integer.parseInt(address.substring(colon + 1)));
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("Вставте адресу одержувача у вигляді IP:порт.");
            }
        }

        @Override public String toString() { return host + ":" + port; }
    }

    public record Receiver(String name, Endpoint address) {
        @Override public String toString() { return name + "  (" + address.host() + ")"; }
    }

    public static List<Endpoint> addresses(int tcpPort) throws SocketException {
        return interfaces().stream().map(InterfaceAddress::getAddress).distinct()
                .sorted(Comparator.comparing((InetAddress address) -> !address.isSiteLocalAddress()))
                .map(address -> new Endpoint(address.getHostAddress(), tcpPort)).toList();
    }

    private static List<InterfaceAddress> interfaces() throws SocketException {
        List<InterfaceAddress> found = new ArrayList<>();
        Enumeration<NetworkInterface> adapters = NetworkInterface.getNetworkInterfaces();
        while (adapters != null && adapters.hasMoreElements()) {
            NetworkInterface adapter = adapters.nextElement();
            if (!adapter.isUp() || adapter.isLoopback()) continue;
            for (InterfaceAddress address : adapter.getInterfaceAddresses()) {
                if (address.getAddress() instanceof Inet4Address && !address.getAddress().isLoopbackAddress())
                    found.add(address);
            }
        }
        return found;
    }

    public static DatagramSocket advertise(int tcpPort) throws IOException {
        return advertise(tcpPort, PORT, System.getenv("COMPUTERNAME"));
    }

    static DatagramSocket advertise(int tcpPort, int udpPort, String name) throws IOException {
        DatagramSocket socket = new DatagramSocket(new InetSocketAddress("0.0.0.0", udpPort));
        String label = name == null ? "" : name.replaceAll("\\p{C}", "").strip();
        if (label.isEmpty()) label = "Архіватор";
        if (label.length() > 40) label = label.substring(0, 40);
        String caption = label;
        Thread listener = new Thread(() -> {
            try {
                byte[] buffer = new byte[PACKET_SIZE];
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                while (!socket.isClosed()) {
                    packet.setLength(buffer.length);
                    socket.receive(packet);
                    String message = read(packet);
                    if (!message.startsWith(QUERY)) continue;
                    String token = message.substring(QUERY.length());
                    if (!token.matches("[0-9a-f]{32}")) continue;
                    byte[] reply = (REPLY + token + " " + tcpPort + " " + caption).getBytes(StandardCharsets.UTF_8);
                    socket.send(new DatagramPacket(reply, reply.length, packet.getSocketAddress()));
                }
            } catch (IOException ignored) {
                socket.close();
            }
        }, "archivator-discovery");
        listener.setDaemon(true);
        listener.start();
        return socket;
    }

    public static List<Receiver> find(PeerTransfer.Control control) throws IOException {
        Set<InetAddress> destinations = new LinkedHashSet<>();
        for (InterfaceAddress address : interfaces())
            if (address.getBroadcast() != null) destinations.add(address.getBroadcast());
        if (destinations.isEmpty()) return List.of();
        return find(control, List.copyOf(destinations), PORT);
    }

    static List<Receiver> find(PeerTransfer.Control control, List<InetAddress> destinations, int udpPort)
            throws IOException {
        String token = UUID.randomUUID().toString().replace("-", "");
        byte[] query = (QUERY + token).getBytes(StandardCharsets.UTF_8);
        String prefix = REPLY + token + " ";
        var found = new LinkedHashMap<Endpoint, Receiver>();
        try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress("0.0.0.0", 0))) {
            control.attach(socket);
            try {
                socket.setBroadcast(true);
                long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1400);
                long next = 0;
                byte[] buffer = new byte[PACKET_SIZE];
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                while (System.nanoTime() < end && found.size() < 64) {
                    control.check();
                    long now = System.nanoTime();
                    if (now >= next) {
                        sendQueries(socket, query, destinations, udpPort);
                        next = now + TimeUnit.MILLISECONDS.toNanos(500);
                    }
                    socket.setSoTimeout(150);
                    packet.setLength(buffer.length);
                    try { socket.receive(packet); }
                    catch (SocketTimeoutException timeout) { continue; }
                    if (packet.getPort() != udpPort) continue;
                    String reply = read(packet);
                    if (!reply.startsWith(prefix)) continue;
                    String[] parts = reply.substring(prefix.length()).split(" ", 2);
                    if (parts.length != 2 || parts[1].isBlank() || parts[1].length() > 40
                            || parts[1].matches("(?s).*\\p{C}.*")) continue;
                    try {
                        var address = new Endpoint(packet.getAddress().getHostAddress(), Integer.parseInt(parts[0]));
                        found.putIfAbsent(address, new Receiver(parts[1], address));
                    } catch (IllegalArgumentException ignored) { }
                }
            } finally { control.detach(socket); }
        }
        return found.values().stream().sorted(Comparator.comparing(Receiver::name)
                .thenComparing(receiver -> receiver.address().host())).toList();
    }

    private static void sendQueries(DatagramSocket socket, byte[] query, List<InetAddress> destinations, int port) {
        for (InetAddress address : destinations) {
            try { socket.send(new DatagramPacket(query, query.length, address, port)); }
            catch (IOException ignored) { }
        }
    }

    private static String read(DatagramPacket packet) {
        return new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
    }
}

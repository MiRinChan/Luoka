package io.github.libreluoka.naruru;

import java.util.LinkedHashMap;
import java.util.Map;

/** Rejects obsolete discovery callbacks and selects endpoints for the paired device. */
final class WirelessDiscoveryState {
    private final Map<String, Long> pairingTickets = new LinkedHashMap<>();
    private final Map<String, Long> connectTickets = new LinkedHashMap<>();
    private final Map<String, String> pairingEndpoints = new LinkedHashMap<>();
    private final Map<String, String> connectEndpoints = new LinkedHashMap<>();
    private long generation;
    private long nextTicket;
    private String pairedGuid = "";

    synchronized long reset() {
        generation++;
        pairingTickets.clear();
        connectTickets.clear();
        pairingEndpoints.clear();
        connectEndpoints.clear();
        return generation;
    }

    synchronized boolean isCurrent(long epoch) {
        return generation == epoch;
    }

    synchronized long found(long epoch, String name, boolean pairing) {
        if (!isCurrent(epoch) || name == null || name.isEmpty()) return 0;
        long ticket = ++nextTicket;
        tickets(pairing).put(name, ticket);
        return ticket;
    }

    synchronized boolean resolved(long epoch, long ticket, String name,
            String endpoint, boolean pairing) {
        Long current = tickets(pairing).get(name);
        if (!isCurrent(epoch) || ticket == 0 || current == null || current != ticket
                || endpoint == null || endpoint.isEmpty()) return false;
        endpoints(pairing).put(name, endpoint);
        return true;
    }

    synchronized void lost(long epoch, String name, boolean pairing) {
        if (!isCurrent(epoch)) return;
        tickets(pairing).remove(name);
        endpoints(pairing).remove(name);
    }

    synchronized void setPairedGuid(String guid) {
        pairedGuid = guid == null ? "" : guid;
    }

    synchronized String pairingName() {
        String selected = "";
        for (String name : pairingEndpoints.keySet()) selected = name;
        return selected;
    }

    synchronized String pairingEndpoint() {
        return pairingEndpoints.getOrDefault(pairingName(), "");
    }

    synchronized String connectName() {
        if (!pairedGuid.isEmpty()) {
            return connectEndpoints.containsKey(pairedGuid) ? pairedGuid : "";
        }
        String selected = "";
        for (String name : connectEndpoints.keySet()) selected = name;
        return selected;
    }

    synchronized String connectEndpoint() {
        return connectEndpoints.getOrDefault(connectName(), "");
    }

    synchronized String[] snapshot() {
        return new String[] {pairingName(), pairingEndpoint(), connectName(), connectEndpoint()};
    }

    private Map<String, Long> tickets(boolean pairing) {
        return pairing ? pairingTickets : connectTickets;
    }

    private Map<String, String> endpoints(boolean pairing) {
        return pairing ? pairingEndpoints : connectEndpoints;
    }
}

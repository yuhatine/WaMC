package cv.yuhtine.wamc.bridge;

import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Bounded, thread-safe ring buffer of the most recent bridge events. */
public final class EventLog {

    private final ArrayDeque<JsonObject> events = new ArrayDeque<>();
    private final int capacity;

    public EventLog(int capacity) {
        this.capacity = Math.max(10, capacity);
    }

    public synchronized void add(JsonObject event) {
        events.addLast(event);
        while (events.size() > capacity) {
            events.removeFirst();
        }
    }

    public synchronized List<JsonObject> recent(int limit) {
        int size = Math.max(1, Math.min(limit, events.size()));
        List<JsonObject> out = new ArrayList<>(size);
        var iterator = events.descendingIterator();
        while (iterator.hasNext() && out.size() < size) {
            out.add(iterator.next());
        }
        return out;
    }

    public synchronized String toJson(int limit) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true,\"count\":").append(Math.min(limit, events.size())).append(",\"events\":[");
        List<JsonObject> items = recent(limit);
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(items.get(i).toString());
        }
        return sb.append("]}").toString();
    }

    public synchronized int size() {
        return events.size();
    }
}
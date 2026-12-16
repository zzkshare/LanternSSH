package dev.lantern.browser;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** Device-local metadata and SSH host pins, kept separate from transient credentials. */
public final class ProfileStore {
    // AtomicFile guarantees atomic replacement but does not coordinate concurrent callers.
    private static final Object PROFILE_LOCK = new Object();
    private static final Object PIN_LOCK = new Object();
    private final AtomicFile connections;
    private final AtomicFile pins;

    public ProfileStore(Context context) {
        File directory = context.getNoBackupFilesDir();
        connections = new AtomicFile(new File(directory, "connections.json"));
        pins = new AtomicFile(new File(directory, "known-hosts.json"));
    }

    public List<Profile> load() {
        synchronized (PROFILE_LOCK) {
            try {
                List<Profile> result = new ArrayList<>();
                JSONObject data = read(connections);
                if (data == null) return result;
                JSONArray list = data.getJSONArray("profiles");
                for (int i = 0; i < list.length(); i++) {
                    JSONObject p = list.getJSONObject(i);
                    List<Mapping> mappings = new ArrayList<>();
                    JSONArray items = p.getJSONArray("mappings");
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject m = items.getJSONObject(j);
                        mappings.add(Mapping.restore(text(m, "name"), number(m, "localPort"),
                                text(m, "host"), number(m, "port"), field(m, "https", Boolean.class),
                                text(m, "path"), m.has("autoName") ? field(m, "autoName", Boolean.class) : null));
                    }
                    result.add(new Profile(text(p, "id"), text(p, "name"), text(p, "host"),
                            number(p, "port"), text(p, "username"), mappings));
                }
                validate(result);
                return result;
            } catch (IOException | JSONException | IllegalArgumentException e) {
                throw new IllegalStateException("无法读取已保存的连接，已保留原文件", e);
            }
        }
    }

    public void save(List<Profile> profiles) {
        synchronized (PROFILE_LOCK) {
            validate(profiles);
            load(); // Never replace a damaged file or a version we do not understand.
            try {
                JSONArray list = new JSONArray();
                for (Profile p : profiles) {
                    JSONArray items = new JSONArray();
                    for (Mapping m : p.mappings) {
                        items.put(new JSONObject().put("name", m.name).put("localPort", m.localPort)
                                .put("host", m.host).put("port", m.port).put("https", m.https)
                                .put("path", m.path).put("autoName", m.autoName));
                    }
                    list.put(new JSONObject().put("id", p.id).put("name", p.name).put("host", p.host)
                            .put("port", p.port).put("username", p.username).put("mappings", items));
                }
                write(connections, new JSONObject().put("profiles", list));
            } catch (IOException | JSONException e) {
                throw new IllegalStateException("无法保存连接，请检查设备存储空间", e);
            }
        }
    }

    private static void validate(List<Profile> profiles) {
        Set<String> ids = new HashSet<>();
        for (Profile profile : profiles) {
            profile.validate();
            if (!ids.add(profile.id)) throw new IllegalArgumentException("连接标识重复");
        }
    }

    public String fingerprint(String host, int port) {
        synchronized (PIN_LOCK) {
            return readPins().optString(endpoint(host, port), null);
        }
    }

    public void trust(String host, int port, String fingerprint) {
        synchronized (PIN_LOCK) {
            String key = endpoint(host, port);
            String value = checkedFingerprint(fingerprint);
            JSONObject entries = readPins();
            if (entries.has(key)) {
                if (value.equals(entries.optString(key))) return;
                throw new IllegalStateException("SSH 主机指纹已更改，请核实后再重置信任");
            }
            try {
                entries.put(key, value);
                write(pins, new JSONObject().put("hosts", entries));
            } catch (JSONException | IOException e) {
                throw new IllegalStateException("无法保存 SSH 主机指纹", e);
            }
        }
    }

    public void forget(String host, int port) {
        synchronized (PIN_LOCK) {
            JSONObject entries = readPins();
            if (entries.remove(endpoint(host, port)) == null) return;
            try {
                write(pins, new JSONObject().put("hosts", entries));
            } catch (JSONException | IOException e) {
                throw new IllegalStateException("无法重置 SSH 主机指纹", e);
            }
        }
    }

    private JSONObject readPins() {
        try {
            JSONObject data = read(pins);
            if (data == null) return new JSONObject();
            JSONObject entries = data.getJSONObject("hosts");
            Iterator<String> keys = entries.keys();
            while (keys.hasNext()) checkedFingerprint(text(entries, keys.next()));
            return entries;
        } catch (IOException | JSONException | IllegalArgumentException e) {
            throw new IllegalStateException("无法读取 SSH 主机指纹，已停止验证", e);
        }
    }

    private static String endpoint(String host, int port) {
        String normalized = Profile.normalizeHost(host);
        Profile.validateEndpoint(normalized, port, "SSH");
        return "[" + normalized + "]:" + port;
    }

    private static String checkedFingerprint(String pin) {
        if (pin == null || !pin.matches("SHA256:[A-Za-z0-9+/]{43}=?")) {
            throw new IllegalArgumentException("SSH 主机指纹格式有误");
        }
        return pin.replace("=", "");
    }

    // Android's getString/getInt coerce JSON null and floating point values.
    // Reject them before a damaged host or port is used or saved back to disk.
    private static <T> T field(JSONObject data, String key, Class<T> type) throws JSONException {
        Object value = data.get(key);
        if (!type.isInstance(value)) throw new JSONException("Invalid field " + key);
        return type.cast(value);
    }

    private static String text(JSONObject data, String key) throws JSONException {
        return field(data, key, String.class);
    }

    private static int number(JSONObject data, String key) throws JSONException {
        return field(data, key, Integer.class);
    }

    private static JSONObject read(AtomicFile file) throws IOException, JSONException {
        try {
            ByteBuffer bytes = ByteBuffer.wrap(file.readFully());
            JSONObject data = new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(bytes).toString());
            if (number(data, "version") != 1) throw new IOException("Unsupported format");
            return data;
        } catch (FileNotFoundException e) {
            File base = file.getBaseFile();
            if (base.exists() || new File(base.getPath() + ".bak").exists()
                    || !base.getParentFile().canRead()) throw e;
            return null;
        }
    }

    private static void write(AtomicFile file, JSONObject data) throws IOException, JSONException {
        byte[] bytes = data.put("version", 1).toString().getBytes(StandardCharsets.UTF_8);
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(bytes);
            file.finishWrite(stream);
        } catch (IOException | RuntimeException e) {
            file.failWrite(stream);
            throw e;
        }
    }
}

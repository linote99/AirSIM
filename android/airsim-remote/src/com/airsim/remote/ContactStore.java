package com.airsim.remote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** The phone's own address book, used when contacts cannot live on
 *  the gateway: sync is off, the paired gateway is not a Lino gateway
 *  (no /api/contacts there), the gateway is unreachable, or nothing is
 *  paired yet. Same record shape as the gateway store ({name,
 *  numbers[]}) so the contacts page renders either source the same
 *  way. A number belongs to one contact: adding it detaches it from
 *  its previous contact, mirroring the gateway's rule. Local contacts
 *  are never uploaded to the gateway on their own. */
public final class ContactStore {
    private static final String FILE = "airsim_remote_contacts";
    private static final String CONTACTS = "contacts";
    private static final Object LOCK = new Object();

    private final SharedPreferences preferences;

    public ContactStore(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public List<JSONObject> list() {
        synchronized (LOCK) {
            return read();
        }
    }

    /** Adds a number to a contact (creates it on first use). */
    public void add(String name, String number) {
        name = name == null ? "" : name.trim();
        number = sanitize(number);
        if (name.isEmpty() || number.isEmpty()) return;
        synchronized (LOCK) {
            List<JSONObject> contacts = read();
            // A number belongs to one contact: detach it first.
            for (JSONObject contact : contacts) {
                JSONArray numbers = contact.optJSONArray("numbers");
                if (numbers == null) continue;
                for (int i = numbers.length() - 1; i >= 0; i--) {
                    if (number.equals(numbers.optString(i, ""))) numbers.remove(i);
                }
            }
            for (int i = contacts.size() - 1; i >= 0; i--) {
                if (ContactUtil.numbers(contacts.get(i)).isEmpty()) contacts.remove(i);
            }
            JSONObject target = null;
            for (JSONObject contact : contacts) {
                if (name.equals(contact.optString("name", ""))) {
                    target = contact;
                    break;
                }
            }
            if (target == null) {
                try {
                    target = new JSONObject().put("name", name)
                            .put("numbers", new JSONArray());
                    contacts.add(target);
                } catch (Exception ignored) {
                    return;
                }
            }
            try {
                JSONArray numbers = target.optJSONArray("numbers");
                if (numbers == null) numbers = new JSONArray();
                boolean exists = false;
                for (int i = 0; i < numbers.length(); i++) {
                    if (number.equals(numbers.optString(i, ""))) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) numbers.put(number);
                target.put("numbers", numbers);
            } catch (Exception ignored) {}
            write(contacts);
        }
    }

    /** Deletes one number (or the whole contact when number is empty). */
    public void delete(String name, String number) {
        if (name == null || name.isEmpty()) return;
        number = sanitize(number);
        synchronized (LOCK) {
            List<JSONObject> contacts = read();
            for (int i = contacts.size() - 1; i >= 0; i--) {
                JSONObject contact = contacts.get(i);
                if (!name.equals(contact.optString("name", ""))) continue;
                if (number.isEmpty()) {
                    contacts.remove(i);
                    continue;
                }
                JSONArray numbers = contact.optJSONArray("numbers");
                if (numbers == null) continue;
                for (int j = numbers.length() - 1; j >= 0; j--) {
                    if (number.equals(numbers.optString(j, ""))) numbers.remove(j);
                }
                if (numbers.length() == 0) contacts.remove(i);
            }
            write(contacts);
        }
    }

    /** Same sanitizing as the gateway: digits, +, * and # only, max 32. */
    private static String sanitize(String number) {
        if (number == null) return "";
        String cleaned = number.replaceAll("[^0-9+*#]", "");
        return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
    }

    private List<JSONObject> read() {
        List<JSONObject> result = new ArrayList<>();
        try {
            JSONArray encoded = new JSONArray(preferences.getString(CONTACTS, "[]"));
            for (int index = 0; index < encoded.length(); index++) {
                JSONObject value = encoded.optJSONObject(index);
                if (value != null) result.add(value);
            }
        } catch (Exception ignored) {}
        return result;
    }

    private void write(List<JSONObject> contacts) {
        JSONArray encoded = new JSONArray();
        for (JSONObject contact : contacts) encoded.put(contact);
        preferences.edit().putString(CONTACTS, encoded.toString()).apply();
    }
}

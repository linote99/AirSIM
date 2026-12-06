package com.airsim.remote;

import android.content.Context;
import android.database.Cursor;
import android.provider.ContactsContract;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One-shot import of the phone's system address book into the app's
 *  local contact store. Imported contacts are local only: they are
 *  never uploaded to the gateway, exactly like other v24 local
 *  contacts. Numbers already present are skipped, never duplicated. */
public final class ContactImporter {
    public static final class Result {
        /** Contacts that gained at least one new number. */
        public final int imported;
        /** Contacts with numbers, all of them already present. */
        public final int skipped;
        /** Contacts found with at least one number. */
        public final int total;

        public Result(int imported, int skipped, int total) {
            this.imported = imported;
            this.skipped = skipped;
            this.total = total;
        }
    }

    public static Result importFromSystem(Context context, ContactStore store) {
        Set<String> existing = new HashSet<>();
        for (JSONObject contact : store.list()) {
            existing.addAll(ContactUtil.numbers(contact));
        }
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, List<String>> numbersById = new LinkedHashMap<>();
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER},
                    null, null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            if (cursor != null) {
                int idColumn = cursor.getColumnIndex(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID);
                int nameColumn = cursor.getColumnIndex(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
                int numberColumn = cursor.getColumnIndex(
                        ContactsContract.CommonDataKinds.Phone.NUMBER);
                while (cursor.moveToNext()) {
                    String number = normalize(cursor.getString(numberColumn));
                    if (number.isEmpty()) continue;
                    String id = cursor.getString(idColumn);
                    if (id == null) id = number;
                    String name = cursor.getString(nameColumn);
                    if (name == null || name.isBlank()) name = number;
                    names.putIfAbsent(id, name);
                    List<String> numbers = numbersById.get(id);
                    if (numbers == null) {
                        numbers = new ArrayList<>();
                        numbersById.put(id, numbers);
                    }
                    if (!numbers.contains(number)) numbers.add(number);
                }
            }
        } finally {
            if (cursor != null) cursor.close();
        }
        int imported = 0;
        int skipped = 0;
        for (Map.Entry<String, List<String>> entry : numbersById.entrySet()) {
            String name = names.get(entry.getKey());
            boolean addedAny = false;
            for (String number : entry.getValue()) {
                if (existing.contains(number)) continue;
                store.add(name, number);
                existing.add(number);
                addedAny = true;
            }
            if (addedAny) imported++;
            else skipped++;
        }
        return new Result(imported, skipped, numbersById.size());
    }

    /** Same rule as ContactStore: digits, +, * and # only, max 32. */
    private static String normalize(String number) {
        if (number == null) return "";
        String cleaned = number.replaceAll("[^0-9+*#]", "");
        return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
    }
}

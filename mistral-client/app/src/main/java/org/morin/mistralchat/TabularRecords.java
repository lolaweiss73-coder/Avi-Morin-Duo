package org.morin.mistralchat;

import android.util.Xml;
import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import java.io.IOException;
import java.io.StringReader;

final class TabularRecords {
    static JSONArray csv(String text) throws Exception {
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        JSONArray rows = new JSONArray();
        JSONArray row = new JSONArray();
        JSONArray header = null;
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i <= text.length(); i++) {
            boolean end = i == text.length();
            char ch = end ? '\n' : text.charAt(i);
            if (quoted) {
                if (end) throw new IOException("Unclosed CSV quotation");
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                    else quoted = false;
                } else cell.append(ch);
            } else if (ch == '"' && cell.length() == 0) {
                quoted = true;
            } else if (ch == ',' || ch == '\r' || ch == '\n') {
                if (ch != ',' && row.length() == 0 && cell.length() == 0) continue;
                row.put(cell.toString());
                cell.setLength(0);
                if (ch == ',') continue;
                if (header == null) header = row;
                else {
                    if (row.length() != header.length()) throw new IOException("CSV column count does not match header");
                    JSONObject record = new JSONObject();
                    for (int col = 0; col < row.length(); col++) {
                        String key = header.getString(col);
                        if (key.isEmpty() || record.has(key)) throw new IOException("CSV column names must be unique and nonempty");
                        record.put(key, row.getString(col));
                    }
                    rows.put(record);
                }
                row = new JSONArray();
            } else cell.append(ch);
        }
        return rows;
    }

    static JSONArray xml(String text, String rowTag) throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        parser.setInput(new StringReader(text));
        JSONArray rows = new JSONArray();
        for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event == XmlPullParser.START_TAG && rowTag.equals(parser.getName())) rows.put(element(parser, 0));
        }
        return rows;
    }

    private static JSONObject element(XmlPullParser parser, int depth) throws Exception {
        if (depth > 32) throw new IOException("XML nesting exceeds limit");
        JSONObject result = new JSONObject();
        for (int i = 0; i < parser.getAttributeCount(); i++) result.put("@" + parser.getAttributeName(i), parser.getAttributeValue(i));
        StringBuilder text = new StringBuilder();
        for (int event = parser.next(); event != XmlPullParser.END_TAG; event = parser.next()) {
            if (event == XmlPullParser.END_DOCUMENT) throw new IOException("Incomplete XML element");
            if (event == XmlPullParser.TEXT) text.append(parser.getText());
            if (event == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                JSONObject child = element(parser, depth + 1);
                Object previous = result.opt(tag);
                if (previous == null) result.put(tag, child);
                else if (previous instanceof JSONArray) ((JSONArray) previous).put(child);
                else result.put(tag, new JSONArray().put(previous).put(child));
            }
        }
        if (!text.toString().trim().isEmpty()) result.put("#text", text.toString());
        return result;
    }
}

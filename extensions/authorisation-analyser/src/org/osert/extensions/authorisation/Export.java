package org.osert.extensions.authorisation;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.Json;

import java.util.List;

/** The matrix written out: as a table for a spreadsheet, as data, and as a page in which each cell opens its request and response. */
final class Export {

    private Export() {}

    /** The most of one message that a report carries. */
    static final int MOST = 200_000;

    private static String text(HttpMessage m) {
        if (m == null) return "";
        byte[] raw = m.raw();
        String s = Bytes.str(raw.length > MOST ? java.util.Arrays.copyOf(raw, MOST) : raw);
        return raw.length > MOST ? s + "\n[cut: " + raw.length + " bytes in all]" : s;
    }

    private static String cellText(Engine.Cell c) {
        if (c == null) return "";
        return c.verdict.label + (c.status > 0 ? " " + c.status + " " + c.length : "");
    }

    /** A value for a spreadsheet: quoted, and one that a spreadsheet would run as a formula is made plain text. */
    static String field(String s) {
        String v = s == null ? "" : s;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        return '"' + v.replace("\"", "\"\"") + '"';
    }

    static String csv(List<Account> accounts, List<Engine.Row> rows) {
        StringBuilder out = new StringBuilder("\"#\",\"Method\",\"URL\"");
        for (Account a : accounts) out.append(',').append(field(a.name + (a.master ? " (master)" : "")));
        out.append("\r\n");
        for (Engine.Row r : rows) {
            out.append(r.number).append(',').append(field(r.request.method)).append(',').append(field(r.request.url));
            for (Account a : accounts) out.append(',').append(field(cellText(r.cells.get(a.id))));
            out.append("\r\n");
        }
        return out.toString();
    }

    static String json(List<Account> accounts, List<Engine.Row> rows) {
        StringBuilder out = new StringBuilder("{\"accounts\":[");
        for (int i = 0; i < accounts.size(); i++) {
            Account a = accounts.get(i);
            out.append(i == 0 ? "" : ",").append("{\"name\":").append(Json.quote(a.name)).append(",\"master\":").append(a.master)
                    .append(",\"identity\":").append(Json.quote(a.identity)).append('}');
        }
        out.append("],\"requests\":[");
        for (int i = 0; i < rows.size(); i++) {
            Engine.Row r = rows.get(i);
            out.append(i == 0 ? "" : ",").append("{\"number\":").append(r.number).append(",\"method\":").append(Json.quote(r.request.method))
                    .append(",\"url\":").append(Json.quote(r.request.url)).append(",\"results\":[");
            boolean first = true;
            for (Account a : accounts) {
                Engine.Cell c = r.cells.get(a.id);
                if (c == null) continue;
                out.append(first ? "" : ",").append("{\"account\":").append(Json.quote(a.name)).append(",\"identity\":").append(Json.quote(c.identity))
                        .append(",\"verdict\":").append(Json.quote(c.verdict.label)).append(",\"status\":").append(c.status)
                        .append(",\"length\":").append(c.length).append(",\"error\":").append(Json.quote(c.error))
                        .append(",\"request\":").append(Json.quote(text(c.request))).append(",\"response\":").append(Json.quote(text(c.response))).append('}');
                first = false;
            }
            out.append("]}");
        }
        return out.append("]}\n").toString();
    }

    /** Text for a page: nothing in it can start a tag or end an attribute. */
    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String css(Verdict v) {
        return switch (v) {
            case SAME -> "same";
            case SIMILAR -> "similar";
            case DIFFERENT -> "different";
            case BASELINE -> "baseline";
            default -> "none";
        };
    }

    /**
     * One page with no script and nothing loaded from elsewhere: the matrix, and under it each cell's request and
     * response, opened by the link in its cell.
     */
    static String html(List<Account> accounts, List<Engine.Row> rows) {
        StringBuilder out = new StringBuilder(64_000);
        out.append("<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><title>Authorisation matrix</title>\n<style>\n")
           .append("body{font:14px/1.45 system-ui,sans-serif;margin:24px;color:#1d242c}h1{font-size:22px}h2{font-size:16px;margin:28px 0 6px}\n")
           .append("table{border-collapse:collapse;width:100%}th,td{border:1px solid #c9ced6;padding:5px 8px;text-align:left;vertical-align:top}\n")
           .append("th{background:#eef1f5}td.url{word-break:break-all}a{color:inherit}\n")
           .append(".same{background:#f7c9c9}.similar{background:#fff176}.different{background:#cbe8cb}.baseline{background:#c7dcf5}.none{background:#eee}\n")
           .append("pre{background:#f6f7f9;border:1px solid #c9ced6;padding:10px;overflow:auto;white-space:pre-wrap;word-break:break-all;max-height:420px}\n")
           .append("section{display:none}section:target{display:block}.key span{display:inline-block;padding:2px 8px;margin-right:6px}\n")
           .append("</style></head><body>\n<h1>Authorisation matrix</h1>\n")
           .append("<p class=\"key\"><span class=\"baseline\">Baseline</span> master response. <span class=\"same\">Same</span> identical status and body. ")
           .append("<span class=\"similar\">Similar</span> same status, different body. <span class=\"different\">Different</span> different status. ")
           .append("<span class=\"none\">N/A</span> not evaluated.</p>\n<table><tr><th>#</th><th>Method</th><th>URL</th>");
        for (Account a : accounts) out.append("<th>").append(esc(a.name)).append(a.master ? " (master)" : "").append("</th>");
        out.append("</tr>\n");
        for (Engine.Row r : rows) {
            out.append("<tr><td>").append(r.number).append("</td><td>").append(esc(r.request.method)).append("</td><td class=\"url\">").append(esc(r.request.url)).append("</td>");
            for (int i = 0; i < accounts.size(); i++) {
                Engine.Cell c = r.cells.get(accounts.get(i).id);
                if (c == null) { out.append("<td></td>"); continue; }
                out.append("<td class=\"").append(css(c.verdict)).append("\"><a href=\"#r").append(r.number).append('-').append(i).append("\">")
                   .append(esc(cellText(c))).append("</a></td>");
            }
            out.append("</tr>\n");
        }
        out.append("</table>\n");
        for (Engine.Row r : rows) {
            for (int i = 0; i < accounts.size(); i++) {
                Account a = accounts.get(i);
                Engine.Cell c = r.cells.get(a.id);
                if (c == null) continue;
                out.append("<section id=\"r").append(r.number).append('-').append(i).append("\"><h2>Request ").append(r.number).append(" as ").append(esc(a.name));
                if (!c.identity.isBlank()) out.append(" (").append(esc(c.identity)).append(")");
                out.append(": ").append(esc(cellText(c))).append("</h2>");
                if (!c.error.isBlank()) out.append("<p>").append(esc(c.error)).append("</p>");
                out.append("<pre>").append(esc(text(c.request))).append("</pre><pre>").append(esc(text(c.response))).append("</pre></section>\n");
            }
        }
        return out.append("</body></html>\n").toString();
    }
}

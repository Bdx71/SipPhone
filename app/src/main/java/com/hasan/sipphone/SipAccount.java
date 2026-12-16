package com.hasan.sipphone;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.UUID;

/** One SIP account as entered by the user. */
final class SipAccount {
    String id = UUID.randomUUID().toString();
    String label = "";
    String user = "";
    String password = "";
    String server = "";
    String authUser = "";
    String transport = "UDP";
    String balanceUrl = "";
    String balanceKey = "";
    boolean enabled = true;

    /** The server without the port, used as the SIP domain. */
    String domain() {
        int colon = server.lastIndexOf(':');
        return colon > 0 ? server.substring(0, colon) : server;
    }

    /** Name to show in lists: the label, or user@domain when there is none. */
    String title() {
        return label.isEmpty() ? user + "@" + domain() : label;
    }

    /** Same user on the same domain means the same account. */
    String identityKey() {
        return (user + "@" + domain()).toLowerCase(Locale.ROOT);
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject()
                .put("id", id)
                .put("label", label)
                .put("user", user)
                .put("password", password)
                .put("server", server)
                .put("authUser", authUser)
                .put("transport", transport)
                .put("balanceUrl", balanceUrl)
                .put("balanceKey", balanceKey)
                .put("enabled", enabled);
    }

    static SipAccount fromJson(JSONObject o) {
        SipAccount a = new SipAccount();
        String id = o.optString("id");
        if (!id.isEmpty()) a.id = id;
        a.label = o.optString("label");
        a.user = o.optString("user");
        a.password = o.optString("password");
        a.server = o.optString("server");
        a.authUser = o.optString("authUser");
        a.transport = o.optString("transport", "UDP");
        a.balanceUrl = o.optString("balanceUrl");
        a.balanceKey = o.optString("balanceKey");
        a.enabled = o.optBoolean("enabled", true);
        return a;
    }
}

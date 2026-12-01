package com.cumiland;

public class Site {
    public final String id;
    public final String title;
    public final String url;
    public final String region; // ISO-Land das die Site ggf. braucht ("" = unbekannt)

    public Site(String id, String title, String url) {
        this(id, title, url, "");
    }

    public Site(String id, String title, String url, String region) {
        this.id = id;
        this.title = title;
        this.url = url;
        this.region = region == null ? "" : region;
    }
}

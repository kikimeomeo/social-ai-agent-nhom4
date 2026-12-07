package com.tuankiet.myapplication.model;

import java.io.Serializable;

/** Search attribution and the persistent local file, kept with the draft. */
public class WebImageOption implements Serializable {
    private static final long serialVersionUID = 1L;
    public String imageUrl;
    public String sourceUrl;
    public String title;
    public String provider;
    public String localUri;
    public String creator;
    public String creatorUrl;
    public String license;
    public String licenseVersion;
    public String licenseUrl;
    public String attribution;
}

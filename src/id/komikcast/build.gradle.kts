plugins {
    alias(libs.plugins.hikari.extension)
}

hikari {
    name.set("Komikcast")
    versionCode.set(1)
    libVersion.set("1.1")
    contentWarning.set(ContentWarning.MIXED)

    source {
        lang.set("id")
        baseUrl = "https://komikcast.info"
        versionId.set(1)
    }
}

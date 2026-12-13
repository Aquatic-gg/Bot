package gg.aquatic.bot.stats.source

import kotlin.test.Test
import kotlin.test.assertEquals

class SourceRefsTest {
    private val accepted = mapOf(
        "https://www.spigotmc.org/resources/aquatic-crates.12345/" to SourceRef.Spiget(12345),
        "https://spigotmc.org/resources/12345" to SourceRef.Spiget(12345),
        "https://www.spigotmc.org/resources/aquatic-crates.12345/updates?page=2#top" to SourceRef.Spiget(12345),
        "https://builtbybit.com/resources/aquatic-crates.98765/" to SourceRef.BuiltByBit(98765),
        "https://www.builtbybit.com/resources/987654321/reviews" to SourceRef.BuiltByBit(987654321),
        "https://modrinth.com/plugin/aquatic-crates" to SourceRef.Modrinth("aquatic-crates"),
        "https://modrinth.com/mod/Some_Mod/versions" to SourceRef.Modrinth("Some_Mod"),
        "https://github.com/Aquatic-gg/Crates" to SourceRef.GitHub("Aquatic-gg", "Crates"),
        "https://github.com/aquatic-gg/crates.git" to SourceRef.GitHub("aquatic-gg", "crates"),
        "https://github.com/aquatic-gg/crates/releases/latest" to SourceRef.GitHub("aquatic-gg", "crates"),
        "https://github.com/aquatic-gg/my.plugin" to SourceRef.GitHub("aquatic-gg", "my.plugin"),
        "  https://github.com/aquatic-gg/crates/  " to SourceRef.GitHub("aquatic-gg", "crates"),
        "https://api.spiget.org/v2/resources/12345/versions/latest" to SourceRef.Spiget(12345),
        "https://api.spiget.org/v2/resources/12345" to SourceRef.Spiget(12345),
        "https://api.builtbybit.com/v1/resources/98765" to SourceRef.BuiltByBit(98765),
        "https://api.modrinth.com/v2/project/aquatic-crates/version" to SourceRef.Modrinth("aquatic-crates"),
        "https://api.github.com/repos/aquatic-gg/crates" to SourceRef.GitHub("aquatic-gg", "crates"),
        "https://api.github.com/repos/aquatic-gg/crates/releases/latest" to SourceRef.GitHub("aquatic-gg", "crates"),
    )

    private val refused = listOf(
        "http://www.spigotmc.org/resources/crates.12345/",
        "https://evil.example.com/resources/crates.12345/",
        "https://www.spigotmc.org.evil.example.com/resources/12345",
        "https://spigotmc.org@evil.example.com/resources/12345",
        "https://user:pass@www.spigotmc.org/resources/12345",
        "https://www.spigotmc.org:8443/resources/12345",
        "https://www.spigotmc.org/resources/1234567890",
        "https://www.spigotmc.org/resources/0",
        "https://www.spigotmc.org/resources/crates.12345/../../admin",
        "https://www.spigotmc.org/resources/crates.12345/%2e%2e/x",
        "https://www.spigotmc.org/members/12345",
        "https://builtbybit.com/members/12345",
        "https://modrinth.com/user/someone",
        "https://modrinth.com/plugin/../etc",
        "https://modrinth.com/plugin/" + "a".repeat(65),
        "https://github.com/aquatic-gg",
        "https://github.com/aquatic-gg/crates/issues/5",
        "https://github.com/aquatic-gg/..",
        "https://github.com/aquatic-gg/.git",
        "https://api.github.com/users/aquatic-gg",
        "https://api.spiget.org/v2/authors/12345",
        "https://api.spiget.org/v2/resources/12345/../x",
        "https://api.modrinth.com/v2/user/someone",
        "https://api.builtbybit.com/v1/members/12345",
        "https://127.0.0.1/resources/12345",
        "not a url",
        "",
        "   ",
    )

    @Test
    fun `a recognised marketplace page becomes the typed reference`() {
        for ((url, expected) in accepted) assertEquals(expected, SourceRefs.parse(url), url)
    }

    @Test
    fun `anything else is no reference, so it is never requested`() {
        for (url in refused) assertEquals(null, SourceRefs.parse(url), url)
        assertEquals(null, SourceRefs.parse(null))
        assertEquals(null, SourceRefs.parse("https://github.com/aquatic-gg/" + "a".repeat(300)))
    }

    @Test
    fun `the key names the source, so another source for the same product is a different key`() {
        assertEquals("spiget:12345", SourceRef.Spiget(12345).key)
        assertEquals("builtbybit:12345", SourceRef.BuiltByBit(12345).key)
        assertEquals("modrinth:crates", SourceRef.Modrinth("crates").key)
        assertEquals("github:aquatic-gg/crates", SourceRef.GitHub("aquatic-gg", "crates").key)
    }
}

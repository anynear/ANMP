package app.anynear.anmp.core

import app.anynear.andp.B64
import app.anynear.andp.Key
import app.anynear.andp.Sig
import app.anynear.anmp.AnmpDevice
import app.anynear.anmp.AnmpPersons
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Login with anynear (ADR 0122, ANIP §10a). */
class LoginTest {
    private val req = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, -6, -5, -4, -3, -2, -1)

    /** Same bytes as `PersonConfirmBytes` in ANIP (Go); the signature from Go (Ed25519 seed 1…32) verifies. */
    @Test
    fun confirmBytesMatchAnip() = runTest {
        val msg = AnmpLogin.confirmBytes(AnmpLogin.ISSUER, "feedback", req, 42, "Kim Mustermann ✨", 1795000000)
        assertEquals(
            "YW5pcC92MS9wZXJzb24tY29uZmlybQpodHRwczovL2lkLmFueW5lYXIuYXBwCmZlZWRiYWNrCkFRSURCQVVHQndnSkN2cjdfUDMtX3cKNDIKS2ltIE11c3Rlcm1hbm4g4pyoCjE3OTUwMDAwMDA",
            B64.encode(msg),
        )
        val device = AnmpDevice.of(ByteArray(32) { (it + 1).toByte() }, ByteArray(32) { 7 })
        assertEquals("ebVWLo_mVPlAeLES6KmLp5AfhTrmlb7X4OORC60ElmQ", B64.encode(device.signKey))
        // Signature made by Go for these bytes verifies here; our own one verifies too. Not compared byte for byte:
        // CryptoKit on iOS signs Ed25519 with a random part, which is just as valid for the issuer.
        val key = Key(device.signKey)
        assertTrue(key.verify(msg, Sig(B64.decode("jF3l1T_XBjm1_5n5m1JPsSmzPDpmrI6zbCTAlqQZSEH-cVU3AZX5U1QedpZY7OLlMLM55zE_TBKpqIoxbxwLBg"))))
        assertTrue(key.verify(msg, Sig(device.sign(msg))))
    }

    @Test
    fun linkRoundTripOnBothHosts() {
        val link = AnmpLogin.link("anynear.app", AnmpLogin.ISSUER, req)
        assertTrue(link.startsWith("https://anynear.app/l#"))
        val parsed = assertNotNull(AnmpLogin.parse("Öffne das: $link danke", "anynear.app"))
        assertEquals(AnmpLogin.ISSUER, parsed.issuer)
        assertContentEquals(req, B64.decode(parsed.req))
        assertNotNull(AnmpLogin.parse(link.replace("anynear.app", "anynear.net"), "anynear.net"))
        assertNull(AnmpLogin.parse(link.replace("/l#", "/a#"), "anynear.app"))
        assertNull(AnmpLogin.parse("https://anynear.app/l#AAAA", "anynear.app"))
        assertTrue(AnmpLogin.isLink("https://anynear.app/l#AAAA", "anynear.app"))
        assertFalse(AnmpLogin.isLink("https://anynear.app/legal", "anynear.app"))
    }

    @Test
    fun names() {
        assertEquals("Kim M", AnmpLogin.cleanName("  Kim    M "))
        assertNull(AnmpLogin.cleanName("   "))
        assertNull(AnmpLogin.cleanName("Kim\u0007"))
        assertEquals("✨".repeat(40), AnmpLogin.cleanName("✨".repeat(40)))
        assertEquals("😀".repeat(40), AnmpLogin.cleanName("😀".repeat(40)))
        assertNull(AnmpLogin.cleanName("😀".repeat(41)))
        assertEquals("😀".repeat(40), AnmpLogin.defaultName("😀".repeat(50)))
        assertEquals("Kim", AnmpLogin.defaultName(" Kim "))
    }

    /** A small stand-in for `id -person`: checks the chain, the device and the signature like ID does. */
    private class FakeIssuer(val n: Int = 42) {
        var confirmed: String? = null
        var lastStatus = 0

        suspend fun handle(scope: io.ktor.client.engine.mock.MockRequestHandleScope, r: HttpRequestData) = with(scope) {
            fun json(code: Int, body: String) = respond(body, HttpStatusCode.fromValue(code), headersOf(HttpHeaders.ContentType, "application/json")).also { lastStatus = code }
            when (r.url.encodedPath) {
                "/l/info" -> if (r.url.parameters["r"] == B64.encode(REQ)) {
                    json(200, """{"client":"feedback","name":"Ideen und Wünsche","domain":"feedback.anynear.app","choices":[17,42,80],"exp":9999999999,"more":1}""")
                } else {
                    json(400, """{"error":"abgelaufen"}""")
                }
                "/l/confirm" -> {
                    val o = Json.parseToJsonElement((r.body as TextContent).text).jsonObject
                    val s = { k: String -> o[k]!!.jsonPrimitive.content }
                    val proof = AnmpPersons.verify(B64.decode(s("proof")))
                    val key = B64.decode(s("key"))
                    val chosen = o["n"]!!.jsonPrimitive.int
                    val msg = AnmpLogin.confirmBytes(ISSUER, "feedback", B64.decode(s("r")), chosen, s("name"), o["ts"]!!.jsonPrimitive.long)
                    when {
                        proof == null || proof.list.devices.none { it.signKey.contentEquals(key) } -> json(403, """{"error":"Gerät"}""")
                        !Key(key).verify(msg, Sig(B64.decode(s("sig")))) -> json(403, """{"error":"sig"}""")
                        chosen != n -> json(200, """{"ok":false,"error":"Falsche Zahl"}""")
                        else -> json(200, """{"ok":true}""").also { confirmed = s("name") }
                    }
                }
                else -> json(404, "{}")
            }
        }

        companion object {
            const val ISSUER = "https://id.test"
            val REQ = ByteArray(40) { it.toByte() }
        }
    }

    private fun config(net: FakeNet, issuers: List<String>) = AnmpCoreConfig(
        net.config().networkId, net.config().networkKey, seedUrl = "https://seed.test", timings = TEST_TIMINGS, radioInboxSpace = "",
        radioInboxGrant = "", radioSoftwareSpace = "", radioSoftwareGrant = "", loginIssuers = issuers,
    )

    @Test
    fun confirmSignsWithTheDeviceKeyAndTheChain() = world {
        val issuer = FakeIssuer()
        val http = HttpClient(MockEngine { issuer.handle(this, it) })
        val a = device("Anna", config = config(net, listOf(FakeIssuer.ISSUER)), http = http)
        val text = AnmpLogin.link("anynear.app", FakeIssuer.ISSUER, FakeIssuer.REQ)
        val link = assertNotNull(a.core.parseLoginLink(text))
        val info = a.core.loginInfo(link)
        assertEquals(LoginResult.OK, info.status)
        assertEquals("Ideen und Wünsche", info.name)
        assertEquals("feedback.anynear.app", info.domain)
        assertContentEquals(intArrayOf(17, 42, 80), info.choices)

        assertEquals(LoginResult.BAD_NAME, a.core.confirmLogin(info, 42, " ").status)
        assertEquals(LoginResult.OK, a.core.confirmLogin(info, 42, "  Anna  B ").status)
        assertEquals("Anna B", issuer.confirmed)
        assertEquals(LoginResult.WRONG_NUMBER, a.core.confirmLogin(info, 17, "Anna").status)
    }

    @Test
    fun unknownIssuerAndExpiredRequest() = world {
        val issuer = FakeIssuer()
        val http = HttpClient(MockEngine { issuer.handle(this, it) })
        val a = device("Anna", http = http)
        // Default config: only id.anynear.app.
        assertNull(a.core.parseLoginLink(AnmpLogin.link("anynear.app", FakeIssuer.ISSUER, FakeIssuer.REQ)))
        assertTrue(a.core.isLoginLink(AnmpLogin.link("anynear.app", FakeIssuer.ISSUER, FakeIssuer.REQ)))
        assertNotNull(a.core.parseLoginLink(AnmpLogin.link("anynear.net", AnmpLogin.ISSUER, req)))
        assertEquals(LoginResult.INVALID, a.core.loginInfo(LoginLink(FakeIssuer.ISSUER, B64.encode(FakeIssuer.REQ))).status)

        val b = device("Ben", config = config(net, listOf(FakeIssuer.ISSUER)), http = http)
        assertEquals(LoginResult.EXPIRED, b.core.loginInfo(LoginLink(FakeIssuer.ISSUER, B64.encode(req))).status)
    }

    /** An organisation's issuer (ADR 0130): accepted under the configured base, linking and signing in. */
    @Test
    fun organisationLinksAndSignsIn() = world {
        val org = "A".repeat(43)
        val base = "https://id.org.test"
        val issuer = "$base/$org"
        var kind = AnmpLogin.KIND_LINK
        var claimed = org
        var signed: Pair<String, String>? = null
        var member = true
        var memberDown = false
        var left = false
        val http = HttpClient(MockEngine { r ->
            fun json(code: Int, body: String) = respond(body, HttpStatusCode.fromValue(code), headersOf(HttpHeaders.ContentType, "application/json"))
            when (r.url.encodedPath) {
                "/$org/l/info" -> {
                    val client = if (kind == AnmpLogin.KIND_LINK) "link" else "console"
                    json(200, """{"client":"$client","kind":"$kind","org":"$claimed","org_name":"Feuerwehr Test","name":"Console","domain":"id.org.test","choices":[17,42,80],"exp":9999999999,"person":{"name":"Kim","email":"kim@fw.test"}}""")
                }
                "/$org/l/confirm" -> {
                    val o = Json.parseToJsonElement((r.body as TextContent).text).jsonObject
                    val s = { k: String -> o[k]!!.jsonPrimitive.content }
                    val client = if (kind == AnmpLogin.KIND_LINK) "link" else "console"
                    val msg = AnmpLogin.confirmBytes(issuer, client, B64.decode(s("r")), o["n"]!!.jsonPrimitive.int, s("name"), o["ts"]!!.jsonPrimitive.long)
                    if (!Key(B64.decode(s("key"))).verify(msg, Sig(B64.decode(s("sig"))))) json(403, "{}") else json(200, """{"ok":true}""").also { signed = client to s("name") }
                }
                "/$org/l/member" -> {
                    val o = Json.parseToJsonElement((r.body as TextContent).text).jsonObject
                    val s = { k: String -> o[k]!!.jsonPrimitive.content }
                    val msg = AnmpLogin.memberBytes(issuer, s("action"), o["ts"]!!.jsonPrimitive.long)
                    when {
                        memberDown -> json(502, "{}")
                        !Key(B64.decode(s("key"))).verify(msg, Sig(B64.decode(s("sig")))) -> json(403, "{}")
                        s("action") == "leave" -> json(200, """{"member":false,"left":true,"org":"$org","org_name":"Feuerwehr Test"}""").also { left = true }
                        else -> json(200, """{"member":$member,"org":"$org","org_name":"Feuerwehr Neu"${if (member) ""","person":{"name":"Kim K.","email":"kim@fw.test"}""" else ""}}""")
                    }
                }
                else -> json(404, "{}")
            }
        })
        val cfg = AnmpCoreConfig(
            net.config().networkId, net.config().networkKey, seedUrl = "https://seed.test", timings = TEST_TIMINGS, radioInboxSpace = "",
            radioInboxGrant = "", radioSoftwareSpace = "", radioSoftwareGrant = "", orgIssuerBase = base,
        )
        val a = device("Anna", config = cfg, http = http)
        val link = assertNotNull(a.core.parseLoginLink(AnmpLogin.link("anynear.app", issuer, FakeIssuer.REQ)))
        assertEquals(org, link.org)
        // Not an organisation's address: wrong length, a path below it, another host.
        assertNull(a.core.parseLoginLink(AnmpLogin.link("anynear.app", "$base/short", FakeIssuer.REQ)))
        assertNull(a.core.parseLoginLink(AnmpLogin.link("anynear.app", "$issuer/x", FakeIssuer.REQ)))
        assertNull(a.core.parseLoginLink(AnmpLogin.link("anynear.app", "https://id.org.test.evil.example/$org", FakeIssuer.REQ)))

        val info = a.core.loginInfo(link)
        assertEquals(LoginResult.OK, info.status)
        assertEquals(AnmpLogin.KIND_LINK, info.kind)
        assertEquals("Feuerwehr Test", info.orgName)
        assertEquals("Kim", info.memberName)
        assertEquals("kim@fw.test", info.memberEmail)
        assertEquals(LoginResult.OK, a.core.confirmLogin(info, 42, "").status)
        assertEquals("link" to "-", signed)
        // Linking keeps the organisation with the member the person is there.
        a.core.organisations().single().let {
            assertEquals(org, it.org); assertEquals(issuer, it.issuer); assertEquals("Feuerwehr Test", it.name)
            assertEquals("Kim", it.memberName); assertEquals("kim@fw.test", it.memberEmail); assertEquals(false, it.gone)
        }

        kind = AnmpLogin.KIND_LOGIN
        val login = a.core.loginInfo(link)
        assertEquals(AnmpLogin.KIND_LOGIN, login.kind)
        assertEquals(LoginResult.OK, a.core.confirmLogin(login, 42, "Anna").status)
        assertEquals("console" to "Anna", signed)

        // Signing in keeps the member known from linking; asking the organisation takes its current names.
        assertEquals("Kim", a.core.organisations().single().memberName)
        a.core.refreshOrganisations().single().let { assertEquals("Feuerwehr Neu", it.name); assertEquals("Kim K.", it.memberName); assertEquals(false, it.gone) }
        // A circle on the side of the organisation; one of an organisation the person is not linked to is refused.
        val work = a.core.createCircle("Wache")
        val home = a.core.createCircle("Familie")
        assertEquals(true, a.core.assignToOrganisation(AnmpLogin.ASSIGN_CIRCLE, work.id, org))
        assertEquals(false, a.core.assignToOrganisation(AnmpLogin.ASSIGN_CIRCLE, home.id, "C".repeat(43)))
        a.core.orgAssignments().single().let { assertEquals(AnmpLogin.ASSIGN_CIRCLE, it.kind); assertEquals(work.id, it.id); assertEquals(org, it.org) }
        // No answer changes nothing; removed there shows as gone and stays until the person removes it.
        memberDown = true
        assertEquals(false, a.core.refreshOrganisations().single().gone)
        assertEquals(LoginResult.OFFLINE, a.core.leaveOrganisation(org).status)
        assertEquals(1, a.core.organisations().size)
        memberDown = false
        member = false
        a.core.refreshOrganisations(org).single().let { assertEquals(true, it.gone); assertEquals("Kim K.", it.memberName) }
        assertEquals(LoginResult.OK, a.core.leaveOrganisation(org).status)
        assertEquals(true, left)
        assertEquals(0, a.core.organisations().size)
        // Leaving takes the circle of the organisation along, the private one stays.
        assertEquals(0, a.core.orgAssignments().size)
        assertEquals(listOf(home.id), a.core.circles.first { l -> l.none { it.id == work.id && !it.removed } }.filterNot { it.removed }.map { it.id })
        assertEquals(LoginResult.INVALID, a.core.leaveOrganisation(org).status)

        // The answer must name the organisation of the address.
        claimed = "B".repeat(43)
        assertEquals(LoginResult.INVALID, a.core.loginInfo(link).status)
        // The personal issuer keeps its rules: no organisation, the name is needed.
        assertEquals("", assertNotNull(a.core.parseLoginLink(AnmpLogin.link("anynear.app", AnmpLogin.ISSUER, FakeIssuer.REQ))).org)
    }
}

package http.engine

import http.Certificate

/**
 * Certificates for the tests of TLS, made once with `openssl`, EC P-256, valid until 2126. They secure nothing:
 * their keys are here for anyone to read.
 *
 * [authority] signed both. A client that trusts it trusts [localhost], which is for `localhost` and `127.0.0.1`,
 * and refuses [elsewhere] at `127.0.0.1`, which is for `elsewhere.test`.
 */
object TestCertificates {
    /** The CA, PEM. */
    val authority: String = """
-----BEGIN CERTIFICATE-----
MIIBgDCCASagAwIBAgIUZ+zSJiC7IKeCqG2gu2Try3I4BBcwCgYIKoZIzj0EAwIw
HTEbMBkGA1UEAwwSdHlwZWQtaHR0cCB0ZXN0IENBMCAXDTI2MTIyMDE3NDQyOVoY
DzIxMjYxMTI2MTc0NDI5WjAdMRswGQYDVQQDDBJ0eXBlZC1odHRwIHRlc3QgQ0Ew
WTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQIcMwtZwM06BDMh8LsmNbkpMssqIIr
9PttsrWEOrJZV92Rc/tNHshhvszv/9uY4s9BhJC7GaWWYyAtq4jbJG3bo0IwQDAd
BgNVHQ4EFgQUi1zDqcwwZ/HL1on7mP29HmqkgKswDwYDVR0TAQH/BAUwAwEB/zAO
BgNVHQ8BAf8EBAMCAQYwCgYIKoZIzj0EAwIDSAAwRQIhAINGjBslM3d/DSIlW29l
wA81cDve5DfUD+OR5XVfsCJdAiAGwZXm/FoOyPzpPzcwpgWTed+3qg/PpsfYvmmY
U4UyTA==
-----END CERTIFICATE-----
""".trimIndent()

    val localhost: Certificate = Certificate(
        """
-----BEGIN CERTIFICATE-----
MIIBfzCCASWgAwIBAgIUCAp+cP1mNqE3icojUaheis+ZMpEwCgYIKoZIzj0EAwIw
HTEbMBkGA1UEAwwSdHlwZWQtaHR0cCB0ZXN0IENBMCAXDTI2MTIyMDE3NDQyOVoY
DzIxMjYxMTI2MTc0NDI5WjAQMQ4wDAYDVQQDDAVsb2NhbDBZMBMGByqGSM49AgEG
CCqGSM49AwEHA0IABL9hiIk9EB4Qpev0cMv2x9sulWDW7+Zp5a9S5A19YHM2WgHW
eRQ4q4Suno7xjp4DEJR7X3upYT6B09SQxaY0goCjTjBMMBoGA1UdEQQTMBGCCWxv
Y2FsaG9zdIcEfwAAATAJBgNVHRMEAjAAMA4GA1UdDwEB/wQEAwIHgDATBgNVHSUE
DDAKBggrBgEFBQcDATAKBggqhkjOPQQDAgNIADBFAiEA1h3Mhdb3fXAxpxgnw287
/J8GETxCHYCrXw9BmFP1GyYCIHuH92p23wkmL0dIKRLdK4G6KWO7/4DSjTWE6xXb
Nx0i
-----END CERTIFICATE-----
""".trimIndent(),
        """
-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgr5R2Jr+JEcXbhuKG
jEkCa5lpfFoaFG/ji8IrBDQtELihRANCAAS/YYiJPRAeEKXr9HDL9sfbLpVg1u/m
aeWvUuQNfWBzNloB1nkUOKuErp6O8Y6eAxCUe197qWE+gdPUkMWmNIKA
-----END PRIVATE KEY-----
""".trimIndent(),
    )

    val elsewhere: Certificate = Certificate(
        """
-----BEGIN CERTIFICATE-----
MIIBfjCCASSgAwIBAgIUCAp+cP1mNqE3icojUaheis+ZMpIwCgYIKoZIzj0EAwIw
HTEbMBkGA1UEAwwSdHlwZWQtaHR0cCB0ZXN0IENBMCAXDTI2MTIyMDE3NDQyOVoY
DzIxMjYxMTI2MTc0NDI5WjAQMQ4wDAYDVQQDDAVvdGhlcjBZMBMGByqGSM49AgEG
CCqGSM49AwEHA0IABD8R5LTOnGhiGGIWXzOKm+21a+F/AFffjMA2qIuvOK9q7s8z
L6ZRsbA2wVggbzRyYzKXyAzdsJS4aPx1Zh1/31KjTTBLMBkGA1UdEQQSMBCCDmVs
c2V3aGVyZS50ZXN0MAkGA1UdEwQCMAAwDgYDVR0PAQH/BAQDAgeAMBMGA1UdJQQM
MAoGCCsGAQUFBwMBMAoGCCqGSM49BAMCA0gAMEUCICgS6NGL5xJs9imRvWYocDeZ
nouYAgV4pH1WDhSulLYvAiEAja+PSxPK/muz+ehzIqqOLczx9mlYE0R61+DzVS0p
RE8=
-----END CERTIFICATE-----
""".trimIndent(),
        """
-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgeUbHDfSuBdQl5uiq
BsykrHtMAQOa6HucqPPQCPxo1E6hRANCAAQ/EeS0zpxoYhhiFl8zipvttWvhfwBX
34zANqiLrzivau7PMy+mUbGwNsFYIG80cmMyl8gM3bCUuGj8dWYdf99S
-----END PRIVATE KEY-----
""".trimIndent(),
    )
}

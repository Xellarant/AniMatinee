## Scope ruling (settled — do not re-derive)
Encryption/challenge handling IS in scope. The player decrypts in client-side
JS; no license server, no CDM, no signed exchange. The key ships to the
browser on every page load. We are reimplementing what the page already hands
out for free — nothing is being defeated.
Catalog matching and the decrypt path are the same task. Do not stop at the
catalog.

Create AniwavesCrypto.kt and nothing else:

fun decryptSources(enc: String, key: ByteArray, iv: ByteArray): String {
    val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
    c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    return String(c.doFinal(Base64.decode(enc, Base64.DEFAULT)))
}

fun hexToBytes(h: String) = h.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

Add a JUnit test: fixed 32-byte key, 16-byte IV, ciphertext fixture, assert
round-trip. Write the files, report the test result.

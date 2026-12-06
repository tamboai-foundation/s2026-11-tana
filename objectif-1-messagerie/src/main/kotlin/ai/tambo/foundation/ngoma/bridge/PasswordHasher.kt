package ai.tambo.foundation.ngoma.bridge

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Hachage des mots de passe : PBKDF2-HMAC-SHA256, algorithme standard fourni par Java. */
object PasswordHasher {
    private const val ITERATIONS = 600_000   // nombre de tours : rend chaque essai volontairement lent
    private const val SALT_BYTES = 16        // taille du sel aléatoire
    private const val KEY_BITS = 256         // taille de l'empreinte

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Retourne « tours:sel:empreinte » (sel et empreinte en Base64). */
    fun hash(password: String): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val key = derive(password.toCharArray(), salt, ITERATIONS)
        val b64 = Base64.getEncoder()
        return "$ITERATIONS:${b64.encodeToString(salt)}:${b64.encodeToString(key)}"
    }

    /** Vérifie un mot de passe contre ce qui est enregistré. */
    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split(":")
        if (parts.size != 3) return false
        val iterations = parts[0].toIntOrNull() ?: return false
        val b64 = Base64.getDecoder()
        val salt = try { b64.decode(parts[1]) } catch (e: IllegalArgumentException) { return false }
        val expected = try { b64.decode(parts[2]) } catch (e: IllegalArgumentException) { return false }
        val actual = derive(password.toCharArray(), salt, iterations)
        return MessageDigest.isEqual(expected, actual)   // comparaison à durée constante
    }
}
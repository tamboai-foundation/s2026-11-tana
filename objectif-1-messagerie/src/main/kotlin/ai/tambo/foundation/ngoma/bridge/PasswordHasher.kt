package ai.tambo.foundation.ngoma.bridge

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Hachage des mots de passe : PBKDF2-HMAC-SHA256 avec un sel aléatoire par mot de passe.
 * Format enregistré dans User.passwordHash : pbkdf2$tours$sel(Base64)$empreinte(Base64)
 */
object PasswordHasher {
    private const val PREFIX = "pbkdf2"
    private const val SEP = '$'
    private const val ITERATIONS = 600_000   // nombre de tours : chaque essai est volontairement lent
    private const val SALT_BYTES = 16        // taille du sel aléatoire
    private const val KEY_BITS = 256         // taille de l'empreinte

    private fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Hache un mot de passe avec un sel neuf. */
    fun hash(password: String): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val key = derive(password, salt, ITERATIONS)
        val b64 = Base64.getEncoder()
        return listOf(PREFIX, ITERATIONS, b64.encodeToString(salt), b64.encodeToString(key))
            .joinToString(SEP.toString())
    }

    /** Vrai si l'empreinte enregistrée est au nouveau format. */
    fun isModern(stored: String): Boolean = stored.startsWith(PREFIX + SEP)

    /** Vérifie un mot de passe contre une empreinte au nouveau format. */
    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split(SEP)
        if (parts.size != 4 || parts[0] != PREFIX) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        if (iterations !in 1..5_000_000) return false          // garde-fou contre une valeur absurde
        val decoder = Base64.getDecoder()
        val salt = try { decoder.decode(parts[2]) } catch (e: IllegalArgumentException) { return false }
        val expected = try { decoder.decode(parts[3]) } catch (e: IllegalArgumentException) { return false }
        val actual = derive(password, salt, iterations)
        return MessageDigest.isEqual(expected, actual)         // comparaison à durée constante
    }
}
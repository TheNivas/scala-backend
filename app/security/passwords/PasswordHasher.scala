package com.platform.security.passwords

import javax.inject.Singleton
import org.mindrot.jbcrypt.BCrypt

import java.nio.charset.StandardCharsets
import java.security.{MessageDigest, SecureRandom}
import java.util.Base64

@Singleton
class PasswordHasher {
  private val WorkFactor = 12
  private val random     = new SecureRandom()

  def hashPassword(plain: String): String =
    BCrypt.hashpw(plain, BCrypt.gensalt(WorkFactor))

  def verifyPassword(plain: String, hashed: String): Boolean =
    BCrypt.checkpw(plain, hashed)

  def generateOpaqueToken(numBytes: Int = 32): String = {
    val bytes = new Array[Byte](numBytes)
    random.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding().encodeToString(bytes)
  }

  def sha256Hex(value: String): String = {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.digest(value.getBytes(StandardCharsets.UTF_8)).map("%02x".format(_)).mkString
  }
}

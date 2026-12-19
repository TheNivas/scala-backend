package com.platform.security.jwt

import com.nimbusds.jose.{JWSAlgorithm, JWSHeader}
import com.nimbusds.jose.crypto.{MACSigner, MACVerifier}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import com.platform.errors.AppError
import play.api.Configuration

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.{Date, UUID}
import javax.inject.{Inject, Singleton}
import scala.jdk.CollectionConverters._
import scala.util.Try

final case class JwtClaims(
    subject: UUID,
    email: String,
    roles: Set[String],
    permissions: Set[String],
    tokenType: String,
    issuedAt: Instant,
    expiresAt: Instant,
    jti: Option[String] = None,
    sessionId: Option[UUID] = None
)

@Singleton
class JwtService @Inject() (config: Configuration) {
  private val issuer   = config.get[String]("platform.jwt.issuer")
  private val audience = config.get[String]("platform.jwt.audience")
  private val secretBytes =
    config.get[String]("platform.jwt.signingSecret").getBytes(StandardCharsets.UTF_8)
  private val accessTtlSecs = config.get[Long]("platform.jwt.accessTtlSeconds")

  require(secretBytes.length >= 32, "JWT signing secret must be at least 32 bytes")

  private val AllowedAlgorithm = JWSAlgorithm.HS256
  private val signer           = new MACSigner(secretBytes)
  private val verifier         = new MACVerifier(secretBytes)

  def issueAccessToken(
      userId: UUID,
      email: String,
      roles: Set[String],
      permissions: Set[String],
      now: Instant = Instant.now(),
      sessionId: Option[UUID] = None
  ): String = {
    val exp = now.plusSeconds(accessTtlSecs)
    val claims = new JWTClaimsSet.Builder()
      .issuer(issuer)
      .audience(audience)
      .subject(userId.toString)
      .issueTime(Date.from(now))
      .notBeforeTime(Date.from(now))
      .expirationTime(Date.from(exp))
      .jwtID(UUID.randomUUID().toString)
      .claim("email", email)
      .claim("roles", roles.toSeq.asJava)
      .claim("permissions", permissions.toSeq.asJava)
      .claim("token_type", "access")
      .claim("sid", sessionId.map(_.toString).orNull)
      .build()

    val signed = new SignedJWT(new JWSHeader(AllowedAlgorithm), claims)
    signed.sign(signer)
    signed.serialize()
  }

  def validateAccessToken(
      token: String,
      now: Instant = Instant.now()
  ): Either[AppError, JwtClaims] =
    for {
      signed <- Try(SignedJWT.parse(token)).toEither.left.map(_ =>
        AppError.Unauthorized("Malformed bearer token")
      )
      _ <- Either.cond(
        signed.getHeader.getAlgorithm == AllowedAlgorithm,
        (),
        AppError.Unauthorized("Disallowed JWT algorithm")
      )
      _ <- Either.cond(signed.verify(verifier), (), AppError.Unauthorized("Invalid JWT signature"))
      cs <- Try(signed.getJWTClaimsSet).toEither.left.map(_ =>
        AppError.Unauthorized("Invalid JWT claims")
      )
      _ <- Either.cond(cs.getIssuer == issuer, (), AppError.Unauthorized("Invalid JWT issuer"))
      _ <- Either.cond(
        Option(cs.getAudience).exists(_.asScala.contains(audience)),
        (),
        AppError.Unauthorized("Invalid JWT audience")
      )
      exp <- Option(cs.getExpirationTime)
        .map(_.toInstant)
        .toRight(AppError.Unauthorized("Missing exp claim"))
      _ <- Either.cond(now.isBefore(exp), (), AppError.Unauthorized("Token expired"))
      _ <- Option(cs.getNotBeforeTime)
        .map(_.toInstant)
        .map(nbf =>
          Either.cond(!now.isBefore(nbf), (), AppError.Unauthorized("Token not yet valid"))
        )
        .getOrElse(Right(()))
      tType <- Option(cs.getStringClaim("token_type"))
        .filter(_ == "access")
        .toRight(AppError.Unauthorized("Invalid token type"))
      sub <- Try(UUID.fromString(cs.getSubject)).toEither.left.map(_ =>
        AppError.Unauthorized("Invalid subject")
      )
      email <- Option(cs.getStringClaim("email"))
        .toRight(AppError.Unauthorized("Missing email claim"))
      roles = Option(cs.getStringListClaim("roles")).map(_.asScala.toSet).getOrElse(Set.empty)
      perms = Option(cs.getStringListClaim("permissions")).map(_.asScala.toSet).getOrElse(Set.empty)
      iat   = Option(cs.getIssueTime).map(_.toInstant).getOrElse(now)
    } yield JwtClaims(sub, email, roles, perms, tType, iat, exp)
}

package com.platform.security.oidc

import com.platform.security.passwords.PasswordHasher
import play.api.Configuration
import play.api.libs.ws.WSClient

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

final case class OidcAuthorizationRequest(
    authorizationUrl: String,
    state: String,
    nonce: String,
    codeVerifier: String
)

@Singleton
class OidcClient @Inject() (
    config: Configuration,
    ws: WSClient,
    hasher: PasswordHasher
)(implicit ec: ExecutionContext) {
  private val issuerUri    = config.get[String]("platform.oidc.issuerUri").stripSuffix("/")
  private val clientId     = config.get[String]("platform.oidc.clientId")
  private val clientSecret = config.get[String]("platform.oidc.clientSecret")
  private val redirectUri  = config.get[String]("platform.oidc.redirectUri")

  def buildAuthorizationRequest(): OidcAuthorizationRequest = {
    val state         = hasher.generateOpaqueToken(24)
    val nonce         = hasher.generateOpaqueToken(24)
    val codeVerifier  = hasher.generateOpaqueToken(48)
    val codeChallenge = pkceS256(codeVerifier)

    val params = Seq(
      "response_type"         -> "code",
      "client_id"             -> clientId,
      "redirect_uri"          -> redirectUri,
      "scope"                 -> "openid email profile",
      "state"                 -> state,
      "nonce"                 -> nonce,
      "code_challenge"        -> codeChallenge,
      "code_challenge_method" -> "S256"
    ).map { case (k, v) => s"$k=${URLEncoder.encode(v, StandardCharsets.UTF_8.name())}" }
      .mkString("&")

    OidcAuthorizationRequest(
      authorizationUrl = s"$issuerUri/protocol/openid-connect/auth?$params",
      state = state,
      nonce = nonce,
      codeVerifier = codeVerifier
    )
  }

  def exchangeCode(code: String, codeVerifier: String): Future[Either[String, String]] = {
    val tokenEndpoint = s"$issuerUri/protocol/openid-connect/token"
    ws.url(tokenEndpoint)
      .post(
        Map(
          "grant_type"    -> Seq("authorization_code"),
          "client_id"     -> Seq(clientId),
          "client_secret" -> Seq(clientSecret),
          "redirect_uri"  -> Seq(redirectUri),
          "code"          -> Seq(code),
          "code_verifier" -> Seq(codeVerifier)
        )
      )
      .map { resp =>
        if (resp.status == 200) {
          (resp.json \ "id_token").asOpt[String].toRight("Missing id_token in OIDC token response")
        } else {
          Left(s"OIDC token exchange failed with status ${resp.status}")
        }
      }
  }

  private def pkceS256(verifier: String): String = {
    val digest =
      MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII))
    Base64.getUrlEncoder.withoutPadding().encodeToString(digest)
  }
}

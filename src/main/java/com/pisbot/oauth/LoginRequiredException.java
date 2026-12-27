package com.pisbot.oauth;

/** There is no usable refresh token, so someone has to log in at /oauth/login. */
public class LoginRequiredException extends OAuthException {

    public LoginRequiredException(String reason) {
        super(reason + ". Log in at /oauth/login");
    }
}

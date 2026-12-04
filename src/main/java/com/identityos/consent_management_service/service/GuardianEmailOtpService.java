package com.identityos.consent_management_service.service;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import com.identityos.consent_management_service.web.ApiException;

/** Short-lived challenges for a single local service instance; restarting invalidates outstanding codes. */
@Service
public class GuardianEmailOtpService {
  private record Challenge(String email,byte[] digest,Instant sentAt,int attempts) {}
  private final Map<String,Challenge> challenges=new HashMap<>();
  private final SecureRandom random=new SecureRandom();
  private final JavaMailSender mail;
  private final String from;
  private final Clock clock;
  @org.springframework.beans.factory.annotation.Autowired
  public GuardianEmailOtpService(JavaMailSender mail,@Value("${consent.mail.from:no-reply@identity-os.local}") String from) {
    this(mail,from,Clock.systemUTC());
  }
  GuardianEmailOtpService(JavaMailSender mail,String from,Clock clock) { this.mail=mail;this.from=from;this.clock=clock; }
  public synchronized void send(String notice,String email) {
    Instant now=clock.instant();
    challenges.entrySet().removeIf(entry -> !entry.getValue().sentAt().plusSeconds(300).isAfter(now));
    var prior=challenges.get(notice);
    if(prior!=null && prior.sentAt().plusSeconds(60).isAfter(now))
      throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"Wait 60 seconds before requesting another email OTP.");
    if(challenges.size()>=10000) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"Email verification is busy. Try again later.");
    String code=String.format(Locale.ROOT,"%06d",random.nextInt(1000000));
    var message=new SimpleMailMessage(); message.setFrom(from);message.setTo(email);
    message.setSubject("Parent / guardian consent — email verification");
    message.setText("Your verification code is: "+code+"\n\nThis code expires in 5 minutes. Enter it in the consent notice you opened.\nIf you did not request this code, ignore this email.");
    try { mail.send(message); }
    catch(org.springframework.mail.MailException failure) { throw new ApiException(HttpStatus.BAD_GATEWAY,"Unable to send the email OTP. Check the SMTP / Mailpit connection and try again."); }
    challenges.put(notice,new Challenge(email,hash(notice,email,code),now,0));
  }
  public synchronized void verify(String notice,String email,String code) {
    var challenge=challenges.get(notice);
    if(challenge==null || !challenge.sentAt().plusSeconds(300).isAfter(clock.instant())) {
      challenges.remove(notice);
      throw new ApiException(HttpStatus.BAD_REQUEST,"Email OTP expired or was not requested. Request a new code.");
    }
    if(challenge.attempts()>=5) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"Too many incorrect attempts. Request a new email OTP.");
    if(code==null || !code.matches("[0-9]{6}") || !challenge.email().equals(email)
        || !MessageDigest.isEqual(challenge.digest(),hash(notice,email,code))) {
      challenges.put(notice,new Challenge(challenge.email(),challenge.digest(),challenge.sentAt(),challenge.attempts()+1));
      throw new ApiException(HttpStatus.BAD_REQUEST,"Incorrect email OTP. Check the code sent to the parent's email.");
    }
    challenges.remove(notice);
  }
  private byte[] hash(String notice,String email,String code) {
    try { return MessageDigest.getInstance("SHA-256").digest((notice+"\n"+email+"\n"+code).getBytes(StandardCharsets.UTF_8)); }
    catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
  }
}

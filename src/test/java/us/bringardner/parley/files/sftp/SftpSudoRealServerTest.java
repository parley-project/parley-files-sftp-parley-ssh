package us.bringardner.parley.files.sftp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;

/**
 * sudo through the elevate setting, against a real OpenSSH server (not started here, so the test is
 * skipped unless it is told where): -Dparley.sudo.test.port=2222 -Dparley.sudo.test.user=tester
 * -Dparley.sudo.test.key=/path/to/private-key. On that server the user has passwordless sudo and
 * /srv/rootonly (a folder only root can enter) holds secret.txt with the text "top secret".
 */
public class SftpSudoRealServerTest {

	private static final String PORT = System.getProperty("parley.sudo.test.port");
	private static final String USER = System.getProperty("parley.sudo.test.user", "tester");
	private static final String KEY = System.getProperty("parley.sudo.test.key");
	private static final String SECRET = "/srv/rootonly/secret.txt";

	private static SftpFileSourceFactory connect(String elevate) throws IOException {
		assumeTrue(PORT != null && KEY != null, "no real server given (parley.sudo.test.port and .key)");
		SftpFileSourceFactory f = new SftpFileSourceFactory();
		f.setHost("127.0.0.1");
		f.setPort(Integer.parseInt(PORT));
		f.setUser(USER);
		f.setPrivateKeyFileName(KEY);
		f.setStrictHostKeyChecking("no");
		f.setImplementation("parley");
		f.setElevate(elevate);
		assertTrue(f.connect());
		return f;
	}

	private static String read(FileSource f) throws IOException {
		try (InputStream in = f.getInputStream()) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
		}
	}

	/** the person is refused in the folder; the elevated side, sudo -n sftp-server, can enter it */
	@Test
	void elevatedReachesWhatThePersonCannot() throws Exception {
		SftpFileSourceFactory f = connect("true");
		try {
			assertThrows(IOException.class, () -> f.createFileSource(SECRET).exists(), "the person is refused");
			FileSourceFactory e = f.elevated();
			assertEquals("top secret", read(e.createFileSource(SECRET)));
			// (the same elevated factory again: one second connection, kept)
			assertTrue(f.elevated() == e);
			// (the person's own side is as it was)
			assertThrows(IOException.class, () -> f.createFileSource(SECRET).exists());
		} finally {
			f.disConnect();
		}
	}

	/** what the elevated side writes is root's: the person's side is still refused */
	@Test
	void elevatedWritesAsRoot() throws Exception {
		SftpFileSourceFactory f = connect("true");
		try {
			FileSource out = f.elevated().createFileSource("/srv/rootonly/out.txt");
			try (OutputStream o = out.getOutputStream()) {
				o.write("by root".getBytes(StandardCharsets.UTF_8));
			}
			assertEquals("by root", read(out));
			assertThrows(IOException.class, () -> f.createFileSource("/srv/rootonly/out.txt").exists());
			assertTrue(out.delete());
		} finally {
			f.disConnect();
		}
	}

	/** a command that is not sudo (it can't start) says why */
	@Test
	void aCommandThatFailsSaysWhy() throws Exception {
		SftpFileSourceFactory f = connect("/nonexistent/sftp-server");
		try {
			assertThrows(IOException.class, () -> f.elevated());
		} finally {
			f.disConnect();
		}
	}

	/** without the setting nothing is elevated */
	@Test
	void offByDefault() throws Exception {
		SftpFileSourceFactory f = connect("");
		try {
			assertFalse(f.isElevationAllowed());
			assertThrows(IOException.class, () -> f.elevated());
		} finally {
			f.disConnect();
		}
	}

	// ---- a server whose sudo wants a password: -Dparley.sudo.pwtest.port, .user, .key and .password.
	// The user has "ALL=(ALL) ALL" and "Defaults:user timestamp_timeout=0" in sudoers (sudo does not remember
	// a password between tests); the secret.txt of /srv/rootonly is as above.

	private static final String PW_PORT = System.getProperty("parley.sudo.pwtest.port");
	private static final String PW_USER = System.getProperty("parley.sudo.pwtest.user", "pwtester");
	private static final String PW_KEY = System.getProperty("parley.sudo.pwtest.key");
	private static final String PW = System.getProperty("parley.sudo.pwtest.password");

	private static SftpFileSourceFactory connectPw(String elevatePassword) throws IOException {
		assumeTrue(PW_PORT != null && PW_KEY != null && PW != null, "no password-sudo server given (parley.sudo.pwtest.*)");
		SftpFileSourceFactory f = new SftpFileSourceFactory();
		f.setHost("127.0.0.1");
		f.setPort(Integer.parseInt(PW_PORT));
		f.setUser(PW_USER);
		f.setPrivateKeyFileName(PW_KEY);
		f.setStrictHostKeyChecking("no");
		f.setImplementation("parley");
		f.setElevate("true");
		f.setElevatePassword(elevatePassword);
		assertTrue(f.connect());
		return f;
	}

	/** a prompter that answers with the answers given, and counts the questions */
	private static final class Asker implements us.bringardner.parley.files.credentials.Credentials.Prompter {
		final java.util.List<String> labels = new java.util.ArrayList<>();
		final String[] answers;

		Asker(String... answers) {
			this.answers = answers;
		}

		@Override
		public char[] ask(String label, us.bringardner.parley.files.credentials.CredentialRequest request) {
			labels.add(label);
			return answers[Math.min(labels.size(), answers.length)-1].toCharArray();
		}
	}

	/** the prompt provider keeps what it was answered for the JVM: drop it, and put the earlier prompter back */
	private static void forgetPrompted(us.bringardner.parley.files.credentials.Credentials.Prompter before) {
		us.bringardner.parley.files.credentials.Credentials.get("prompt").ifPresent(p -> {
			if( p instanceof us.bringardner.parley.files.credentials.PromptCredentialProvider ) {
				((us.bringardner.parley.files.credentials.PromptCredentialProvider) p).forget();
			}
		});
		us.bringardner.parley.files.credentials.Credentials.setPrompter(before);
	}

	/** sudo -n is refused, so the password is asked for, once, and sudo -S takes it */
	@Test
	void aPasswordIsAskedForWhenTheServerWantsOne() throws Exception {
		Asker asker = new Asker(PW);
		us.bringardner.parley.files.credentials.Credentials.Prompter before = us.bringardner.parley.files.credentials.Credentials.getPrompter();
		us.bringardner.parley.files.credentials.Credentials.setPrompter(asker);
		SftpFileSourceFactory f = connectPw(null);
		try {
			assertEquals("top secret", read(f.elevated().createFileSource(SECRET)));
			assertEquals(1, asker.labels.size(), asker.labels.toString());
			assertTrue(asker.labels.get(0).contains(PW_USER), asker.labels.get(0));
			// (the person's own side is still refused; more channels of the elevated side need no new question)
			assertThrows(IOException.class, () -> f.createFileSource(SECRET).exists());
			for(int i = 0; i < 3; i++) {
				assertEquals("top secret", read(f.elevated().createFileSource(SECRET)));
			}
			assertEquals(1, asker.labels.size());
		} finally {
			f.disConnect();
			forgetPrompted(before);
		}
	}

	/** with the setting elevatePassword nothing is asked */
	@Test
	void theElevatePasswordSettingIsNotAsked() throws Exception {
		Asker asker = new Asker("never used");
		us.bringardner.parley.files.credentials.Credentials.Prompter before = us.bringardner.parley.files.credentials.Credentials.getPrompter();
		us.bringardner.parley.files.credentials.Credentials.setPrompter(asker);
		SftpFileSourceFactory f = connectPw(PW);
		try {
			assertEquals("top secret", read(f.elevated().createFileSource(SECRET)));
			assertEquals(0, asker.labels.size());
		} finally {
			f.disConnect();
			forgetPrompted(before);
		}
	}

	/** a wrong password is asked for again, three times in all, and then it says so */
	@Test
	void aWrongPasswordIsAskedForThreeTimes() throws Exception {
		Asker asker = new Asker("wrong");
		us.bringardner.parley.files.credentials.Credentials.Prompter before = us.bringardner.parley.files.credentials.Credentials.getPrompter();
		us.bringardner.parley.files.credentials.Credentials.setPrompter(asker);
		SftpFileSourceFactory f = connectPw(null);
		try {
			IOException e = assertThrows(IOException.class, () -> f.elevated());
			assertEquals(3, asker.labels.size(), String.valueOf(e));
			assertTrue(e.getMessage().contains("3 incorrect password attempts"), e.getMessage());
			assertFalse(e.getMessage().contains("wrong"), "the password is not in the message");
		} finally {
			f.disConnect();
			forgetPrompted(before);
		}
	}

	private static final String NOSUDO_USER = System.getProperty("parley.sudo.nosudo.user");
	private static final String NOSUDO_PW = System.getProperty("parley.sudo.nosudo.password", "x");

	/** a user sudo does not allow at all (not in sudoers) is told what sudo says, not "incorrect password" */
	@Test
	void aUserNotInSudoersIsToldSo() throws Exception {
		assumeTrue(PW_PORT != null && PW_KEY != null && NOSUDO_USER != null, "no user outside sudoers given (parley.sudo.nosudo.user)");
		SftpFileSourceFactory f = new SftpFileSourceFactory();
		f.setHost("127.0.0.1");
		f.setPort(Integer.parseInt(PW_PORT));
		f.setUser(NOSUDO_USER);
		f.setPrivateKeyFileName(PW_KEY);
		f.setStrictHostKeyChecking("no");
		f.setImplementation("parley");
		f.setElevate("true");
		f.setElevatePassword(NOSUDO_PW);
		assertTrue(f.connect());
		try {
			IOException e = assertThrows(IOException.class, () -> f.elevated());
			assertTrue(e.getMessage().contains("may not run sudo"), e.getMessage());
			assertFalse(e.getMessage().contains(NOSUDO_PW+"\n"), "the password is not in the message");
		} finally {
			f.disConnect();
		}
	}
}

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
}

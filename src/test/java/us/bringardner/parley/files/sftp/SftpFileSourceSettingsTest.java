package us.bringardner.parley.files.sftp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.memory.MemoryFileSourceFactory;
import us.bringardner.parley.files.sftp.spi.SshProviders;
import us.bringardner.parley.logging.testing.ErrorsExpected;

/**
 * The known_hosts setting can be a FileSource of any file system (here one in memory), not only a path on
 * the local disk, and host keys are checked against it.
 */
public class SftpFileSourceSettingsTest {

	private static FileSource known(String content) throws IOException {
		FileSource f = new MemoryFileSourceFactory().createFileSource("/known_hosts");
		try (OutputStream out = f.getOutputStream()) {
			out.write(content.getBytes(StandardCharsets.UTF_8));
		}
		return f;
	}

	private static SftpFileSourceFactory checking(FileSource knownHosts) throws IOException {
		SftpFileSourceFactory f = new SftpFileSourceFactory();
		Properties p = TestServer.properties(SshProviders.PARLEY, TestServer.port());
		p.remove(SftpFileSourceFactory.PROP_STRICT_HOST_KEY_CHECKING);
		p.put(SftpFileSourceFactory.PROP_KNOWN_HOSTS, knownHosts);
		p.setProperty(SftpFileSourceFactory.PROP_SESSION_KEY, "fs-settings-"+System.nanoTime());
		f.setConnectionProperties(p);
		return f;
	}

	@Test
	void aKnownHostsFileSourceVouchesForTheServer() throws Exception {
		FileSource known = known(SftpBatch22Test.hostEntry(TestServer.port())+" "+SftpBatch22Test.serverKey(TestServer.port())+"\n");
		SftpFileSourceFactory f = checking(known);
		try {
			assertTrue(f.connect());
			// (a saved connection keeps the file's path)
			assertEquals(known.getAbsolutePath(), f.getConnectProperties().getProperty(SftpFileSourceFactory.PROP_KNOWN_HOSTS));
		} finally {
			f.disConnect();
		}
	}

	@ErrorsExpected
	@Test
	void aKnownHostsFileSourceWithoutTheKeyRefusesTheServer() throws Exception {
		FileSource known = known(SftpBatch22Test.hostEntry(TestServer.port())+" "+SftpBatch22Test.SOMEONE_ELSES_KEY+"\n");
		SftpFileSourceFactory f = checking(known);
		IOException e = assertThrows(IOException.class, f::connect);
		assertTrue(e.getMessage().contains(known.getAbsolutePath()), e.getMessage());
		assertTrue(e.getMessage().contains("doesn't match"), e.getMessage());
	}
}

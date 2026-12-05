// ADR 0010 "한 번 확인하고 기록할 것" 1(커밋 응답 유실)을 실제 애플리케이션 구성에서 만드는 일회용 중계다. 로드맵 10-2의 중계 조건을 따른다.
// 예매 서버와 측정용 PostgreSQL 사이에 두고, 선점 INSERT를 실행한 트랜잭션의 COMMIT 하나만 서버로 넘긴 뒤 그 응답을 클라이언트에 전달하지 않고 연결을 닫는다.
// 범용 중계가 아니다. 아래 "지원하는 흐름"만 읽고, 그 밖의 흐름은 그대로 넘기되 재현 성공으로 기록하지 않는다.
//
// 실행(JDK의 소스 파일 직접 실행, 의존성 없음. ./gradlew build에 넣지 않는다):
//   java perf/commit-loss-relay/CommitLossRelay.java <듣는 포트> <서버 주소> <서버 포트> <기록 파일>
//   예: java perf/commit-loss-relay/CommitLossRelay.java 15433 127.0.0.1 15432 relay.log
// 애플리케이션만 이 중계를 거치게 한다: --spring.datasource.url=jdbc:postgresql://localhost:15433/perf?sslmode=disable&gssEncMode=disable
//   SSL과 GSS 암호화를 끄는 것은 메시지를 읽기 위해서다. 측정용 DB는 원래 암호화하지 않는다. 재구성 스크립트와 psql은 서버에 직접 붙는다.
//
// 지원하는 흐름(프로토콜 3.0, 확장 질의):
//   - 시작 메시지가 프로토콜 3.0의 StartupMessage다. SSLRequest, GSSENCRequest, CancelRequest로 시작하는 연결은 읽지 않고 그대로 넘긴다.
//   - Parse(문장 이름 -> SQL), Bind(포털 이름 -> 문장의 SQL과 인자), Execute(포털)로 실제 실행을 추적한다. 이름 없는 문장과 이름 없는
//     포털은 새 Parse, 새 Bind마다 교체된다. Close는 문장과 포털을 지운다. Parse에서 INSERT를 본 것만으로는 실행으로 치지 않는다.
//   - 어떤 연결에서 "insert into hold"가 Execute되면 그 연결을 후보로 정한다. 후보 연결에서 ROLLBACK이 Execute되면 후보를 푼다.
//   - 후보 연결에서 COMMIT이 Execute되면, 그 Execute를 서버로 넘기기 전에 이 연결의 응답을 차단 상태로 바꾼다. 같은 묶음의 Sync도 넘긴다.
//     표적은 프로그램 전체에서 하나다. 그 뒤의 연결과 트랜잭션은 그대로 넘긴다.
//   - 차단 뒤 서버에서 온 메시지는 클라이언트에 보내지 않고 기록한다. CommandComplete(COMMIT)과 ReadyForQuery(I)를 받으면 양쪽 연결을 닫는다.
//   - 후보 연결에서 단순 질의(Query)로 COMMIT, ROLLBACK, INSERT를 보내거나 복사·함수 호출 메시지를 보내면 지원하지 않는 흐름이다. 후보를 풀고 기록한다.
// 기록: 연결마다 번호와 서버의 백엔드 PID(BackendKeyData), 후보 INSERT의 인자(요청 키 포함), 표적 COMMIT, 서버에서 받은 완료 메시지 둘,
//   클라이언트에 전달하지 않은 메시지와 바이트 수, 마지막 판정 줄("RESULT: reproduced ..." 또는 "RESULT: not reproduced ...").
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

public class CommitLossRelay {
	static final Pattern INSERT_HOLD = Pattern.compile("^\\s*insert\\s+into\\s+hold\\b", Pattern.CASE_INSENSITIVE);
	static final Pattern COMMIT = Pattern.compile("^\\s*commit\\s*;?\\s*$", Pattern.CASE_INSENSITIVE);
	// SAVEPOINT로의 ROLLBACK TO는 트랜잭션을 끝내지 않으므로 맞추지 않는다.
	static final Pattern ROLLBACK = Pattern.compile("^\\s*rollback\\s*;?\\s*$", Pattern.CASE_INSENSITIVE);
	static final int PROTOCOL_3 = 196608;
	// 차단한 뒤 서버의 완료 메시지를 기다리는 최대 시간. 넘기면 재현하지 못한 것으로 기록하고 닫는다.
	static final long ARMED_TIMEOUT_MS = 30_000;

	static final AtomicBoolean FIRED = new AtomicBoolean(false);
	static final AtomicInteger IDS = new AtomicInteger();
	static PrintWriter log;

	public static void main(String[] args) throws Exception {
		if (args.length != 4) {
			System.err.println("usage: java CommitLossRelay.java <listen-port> <server-host> <server-port> <log-file>");
			System.exit(2);
		}
		int listen = Integer.parseInt(args[0]);
		String host = args[1];
		int port = Integer.parseInt(args[2]);
		log = new PrintWriter(new OutputStreamWriter(new FileOutputStream(args[3], true), StandardCharsets.UTF_8), true);
		try (ServerSocket server = new ServerSocket(listen, 50, InetAddress.getLoopbackAddress())) {
			log("relay listening on 127.0.0.1:" + listen + " -> " + host + ":" + port + " (pid " + ProcessHandle.current().pid() + ")");
			while (true) {
				Socket client = server.accept();
				Socket upstream;
				try {
					upstream = new Socket(host, port);
				} catch (IOException e) {
					log("cannot connect to the server: " + e);
					client.close();
					continue;
				}
				client.setTcpNoDelay(true);
				upstream.setTcpNoDelay(true);
				new Conn(IDS.incrementAndGet(), client, upstream).start();
			}
		}
	}

	static synchronized void log(String line) {
		String s = OffsetDateTime.now() + " " + line;
		log.println(s);
		System.out.println(s);
	}

	// 연결 하나. 클라이언트 쪽 읽기는 이 스레드가, 서버 쪽 읽기는 따로 띄운 스레드가 한다.
	static final class Conn extends Thread {
		final int id;
		final Socket client;
		final Socket server;
		final Map<String, String> statements = new HashMap<>();
		final Map<String, String> portals = new HashMap<>();
		final Map<String, String> portalParams = new HashMap<>();
		volatile int backendPid = -1;
		// 후보: 이 연결의 진행 중인 트랜잭션에서 "insert into hold"가 실행됐다.
		boolean candidate;
		String candidateParams = "";
		// 표적: 이 연결의 COMMIT을 넘기기 전에 차단했다. 그 뒤 서버의 메시지는 클라이언트에 보내지 않는다.
		volatile boolean blocked;
		volatile long armedAt;
		final List<String> withheld = new ArrayList<>();
		long withheldBytes;
		String commitTag;
		char readyStatus;
		final AtomicBoolean closed = new AtomicBoolean(false);

		Conn(int id, Socket client, Socket server) {
			super("relay-" + id);
			this.id = id;
			this.client = client;
			this.server = server;
			setDaemon(true);
		}

		String who() {
			return "conn " + id + " (client port " + client.getPort() + ", backend pid " + (backendPid < 0 ? "?" : backendPid) + ")";
		}

		@Override
		public void run() {
			try {
				DataInputStream in = new DataInputStream(client.getInputStream());
				OutputStream out = new BufferedOutputStream(server.getOutputStream());
				int len = in.readInt();
				byte[] body = in.readNBytes(len - 4);
				if (body.length != len - 4) throw new EOFException();
				int code = ByteBuffer.wrap(body).getInt();
				out.write(ByteBuffer.allocate(4).putInt(len).array());
				out.write(body);
				out.flush();
				if (code != PROTOCOL_3) {
					log(who() + ": first message code " + code + " is not a protocol 3.0 StartupMessage; passing through without tracking");
					Thread back = new Thread(() -> raw(server, client), "relay-" + id + "-back");
					back.setDaemon(true);
					back.start();
					raw(client, server);
					return;
				}
				log(who() + ": opened");
				Thread back = new Thread(this::serverToClient, "relay-" + id + "-back");
				back.setDaemon(true);
				back.start();
				clientToServer(in, out);
			} catch (IOException e) {
				// 닫힌 연결. 아래에서 정리한다.
			} finally {
				closeBoth();
			}
		}

		// 클라이언트 메시지를 하나씩 읽어 추적하고 넘긴다. 읽을 것이 남아 있으면 모아 두었다가 한 번에 보낸다(같은 묶음을 한 번에 넘긴다).
		void clientToServer(DataInputStream in, OutputStream out) throws IOException {
			while (true) {
				int type = in.read();
				if (type < 0) return;
				int len = in.readInt();
				byte[] body = in.readNBytes(len - 4);
				if (body.length != len - 4) return;
				try {
					track((char) type, body);
				} catch (RuntimeException e) {
					// 읽지 못한 모양의 메시지다. 그대로 넘기고, 후보였다면 풀어서 재현 성공으로 기록하지 않는다.
					log(who() + ": could not read message type '" + (char) type + "' (" + e + "); passed through"
						+ (candidate ? "; UNSUPPORTED flow on a candidate, candidate cleared, not a reproduction" : ""));
					candidate = false;
				}
				out.write(type);
				out.write(ByteBuffer.allocate(4).putInt(len).array());
				out.write(body);
				if (in.available() == 0) out.flush();
				if (type == 'X') {
					out.flush();
					return;
				}
			}
		}

		// 표적을 정하는 판단은 모두 여기서, 그 메시지를 서버로 넘기기 전에 한다.
		void track(char type, byte[] body) {
			Reader r = new Reader(body);
			switch (type) {
				case 'P' -> {
					String name = r.cstring();
					String sql = r.cstring();
					statements.put(name, sql);
				}
				case 'B' -> {
					String portal = r.cstring();
					String statement = r.cstring();
					String sql = statements.get(statement);
					if (sql == null) {
						log(who() + ": Bind refers to unknown statement '" + statement + "' (not tracked)");
						portals.remove(portal);
						portalParams.remove(portal);
						return;
					}
					portals.put(portal, sql);
					portalParams.put(portal, INSERT_HOLD.matcher(sql).find() ? params(r) : "");
				}
				case 'E' -> {
					String portal = r.cstring();
					String sql = portals.get(portal);
					if (sql == null) return;
					if (INSERT_HOLD.matcher(sql).find()) {
						candidate = true;
						candidateParams = portalParams.getOrDefault(portal, "");
						log(who() + ": executed INSERT INTO hold; candidate transaction; params " + candidateParams);
					} else if (ROLLBACK.matcher(sql).matches()) {
						if (candidate) log(who() + ": ROLLBACK executed; candidate cleared");
						candidate = false;
					} else if (COMMIT.matcher(sql).matches() && candidate) {
						candidate = false;
						if (FIRED.compareAndSet(false, true)) {
							armedAt = System.currentTimeMillis();
							blocked = true;
							log(who() + ": TARGET COMMIT (portal '" + portal + "'); responses are blocked before the Execute is forwarded; "
								+ "insert params " + candidateParams);
							watchdog();
						}
					}
				}
				case 'S' -> {
					if (blocked) log(who() + ": Sync after the target Execute forwarded to the server");
				}
				case 'C' -> {
					char kind = (char) r.byte1();
					String name = r.cstring();
					if (kind == 'S') statements.remove(name);
					else if (kind == 'P') {
						portals.remove(name);
						portalParams.remove(name);
					}
				}
				case 'Q' -> {
					String sql = r.cstring();
					boolean relevant = INSERT_HOLD.matcher(sql).find() || COMMIT.matcher(sql).matches() || ROLLBACK.matcher(sql).matches();
					if (relevant && (candidate || INSERT_HOLD.matcher(sql).find())) {
						log(who() + ": UNSUPPORTED flow: simple query '" + sql.strip() + "' on a candidate or for INSERT INTO hold; candidate cleared, not a reproduction");
						candidate = false;
					}
				}
				case 'd', 'c', 'f', 'F' -> {
					if (candidate) {
						log(who() + ": UNSUPPORTED flow: message type '" + type + "' on a candidate; candidate cleared, not a reproduction");
						candidate = false;
					}
				}
				default -> {
				}
			}
		}

		// Bind의 인자를 글로 남긴다. 텍스트 형식은 UTF-8 문자열로, 이진 형식은 16진수로 적는다.
		static String params(Reader r) {
			int nf = r.int16();
			short[] formats = new short[nf];
			for (int i = 0; i < nf; i++) formats[i] = (short) r.int16();
			int np = r.int16();
			StringBuilder sb = new StringBuilder("[");
			for (int i = 0; i < np; i++) {
				int len = r.int32();
				int format = nf == 0 ? 0 : (nf == 1 ? formats[0] : formats[i]);
				sb.append(i == 0 ? "" : ", ").append('$').append(i + 1).append('=');
				if (len < 0) sb.append("null");
				else {
					byte[] v = r.bytes(len);
					sb.append(format == 0 ? "'" + new String(v, StandardCharsets.UTF_8) + "'" : "0x" + HexFormat.of().formatHex(v));
				}
			}
			return sb.append(']').toString();
		}

		// 서버 메시지를 하나씩 읽는다. 차단 전에는 넘기고, 차단 뒤에는 넘기지 않고 기록한다.
		void serverToClient() {
			try {
				DataInputStream in = new DataInputStream(server.getInputStream());
				OutputStream out = new BufferedOutputStream(client.getOutputStream());
				while (true) {
					int type = in.read();
					if (type < 0) {
						if (blocked) finish("not reproduced: the server closed the connection before ReadyForQuery");
						return;
					}
					int len = in.readInt();
					byte[] body = in.readNBytes(len - 4);
					if (body.length != len - 4) return;
					if (type == 'K' && body.length >= 4) {
						backendPid = ByteBuffer.wrap(body).getInt();
						log(who() + ": backend key data received");
					}
					if (!blocked) {
						out.write(type);
						out.write(ByteBuffer.allocate(4).putInt(len).array());
						out.write(body);
						if (in.available() == 0) out.flush();
						continue;
					}
					withheldBytes += 1 + len;
					Reader r = new Reader(body);
					switch ((char) type) {
						case 'C' -> {
							commitTag = r.cstring();
							withheld.add("CommandComplete(" + commitTag + ")");
						}
						case 'Z' -> {
							readyStatus = (char) r.byte1();
							withheld.add("ReadyForQuery(" + readyStatus + ")");
						}
						case 'E' -> withheld.add("ErrorResponse(" + errorText(r) + ")");
						default -> withheld.add("message '" + (char) type + "' (" + len + " bytes)");
					}
					log(who() + ": from server, NOT delivered to the client: " + withheld.get(withheld.size() - 1));
					if (type == 'Z') {
						if ("COMMIT".equals(commitTag) && readyStatus == 'I') {
							finish("reproduced: the server completed the COMMIT (CommandComplete(COMMIT), ReadyForQuery(I)); none of it was delivered to the client");
						} else {
							finish("not reproduced: the server replied " + withheld + " to the target COMMIT");
						}
						return;
					}
				}
			} catch (IOException e) {
				if (blocked) finish("not reproduced: " + e);
			} finally {
				closeBoth();
			}
		}

		static String errorText(Reader r) {
			StringBuilder sb = new StringBuilder();
			while (r.remaining() > 0) {
				int f = r.byte1();
				if (f == 0) break;
				String v = r.cstring();
				if (f == 'C' || f == 'M') sb.append(sb.length() == 0 ? "" : " ").append((char) f).append('=').append(v);
			}
			return sb.toString();
		}

		void watchdog() {
			Thread t = new Thread(() -> {
				try {
					Thread.sleep(ARMED_TIMEOUT_MS);
				} catch (InterruptedException e) {
					return;
				}
				if (!closed.get()) finish("not reproduced: no ReadyForQuery within " + ARMED_TIMEOUT_MS + " ms after the target COMMIT");
			}, "relay-" + id + "-watchdog");
			t.setDaemon(true);
			t.start();
		}

		synchronized void finish(String result) {
			if (closed.get()) return;
			log(who() + ": withheld from the client: " + withheld.size() + " message(s), " + withheldBytes + " byte(s): " + withheld);
			log("RESULT: " + result + "; " + who() + "; insert params " + candidateParams);
			closeBoth();
			log(who() + ": closed both sides");
		}

		void closeBoth() {
			if (!closed.compareAndSet(false, true)) return;
			try {
				client.close();
			} catch (IOException ignored) {
			}
			try {
				server.close();
			} catch (IOException ignored) {
			}
		}

		void raw(Socket from, Socket to) {
			try {
				InputStream in = from.getInputStream();
				OutputStream out = to.getOutputStream();
				in.transferTo(out);
			} catch (IOException ignored) {
			} finally {
				closeBoth();
			}
		}
	}

	// 메시지 본문 읽기. 범위를 넘으면 IllegalStateException이다(지원하지 않는 모양).
	static final class Reader {
		final ByteBuffer b;

		Reader(byte[] body) {
			b = ByteBuffer.wrap(body);
		}

		int remaining() {
			return b.remaining();
		}

		int byte1() {
			return b.get() & 0xff;
		}

		int int16() {
			return b.getShort();
		}

		int int32() {
			return b.getInt();
		}

		byte[] bytes(int n) {
			byte[] v = new byte[n];
			b.get(v);
			return v;
		}

		String cstring() {
			int start = b.position();
			while (b.get() != 0) {
			}
			return new String(b.array(), start, b.position() - start - 1, StandardCharsets.UTF_8);
		}
	}
}

"""Worker processes over plain pipes. multiprocessing.Pool needs named semaphores, which Android lacks."""
import pickle
import queue
import subprocess
import sys
import threading


def send(f, x):
    b = pickle.dumps(x, pickle.HIGHEST_PROTOCOL)
    f.write(len(b).to_bytes(8, "little"))
    f.write(b)
    f.flush()


def receive(f):
    h = f.read(8)
    if len(h) < 8:
        return None
    n = int.from_bytes(h, "little")
    b = f.read(n)
    if len(b) < n:
        raise EOFError("a worker's message is cut short")
    return pickle.loads(b)


class Pool:
    """Pool(n, script, args): n copies of `python -I script --worker args`, each running serve()."""

    def __init__(self, n, script, args):
        self.p = [subprocess.Popen([sys.executable, "-I", str(script), "--worker", *map(str, args)],
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE) for _ in range(n)]

    def __enter__(self):
        return self

    def __exit__(self, *_):
        for p in self.p:
            p.stdin.close()
        for p in self.p:
            p.wait()

    def map_unordered(self, work, size=4):
        """Results in any order. A worker that dies raises instead of losing its part of the work."""
        chunks = queue.SimpleQueue()
        out = queue.Queue()
        for i in range(0, len(work), size):
            chunks.put(work[i:i + size])

        def feed(p):
            try:
                while True:
                    try:
                        c = chunks.get_nowait()
                    except queue.Empty:
                        break
                    send(p.stdin, c)
                    r = receive(p.stdout)
                    if r is None:
                        raise RuntimeError("a worker stopped, exit code %s" % p.wait())
                    out.put(r)
                out.put(None)
            except BaseException as e:
                out.put(e)
        for p in self.p:
            threading.Thread(target=feed, args=(p,), daemon=True).start()
        left = len(self.p)
        while left:
            r = out.get()
            if r is None:
                left -= 1
            elif isinstance(r, BaseException):
                raise r
            else:
                yield from r


def serve(job):
    f, g = sys.stdin.buffer, sys.stdout.buffer
    sys.stdout = sys.stderr                      # a stray print must not damage the messages
    while (c := receive(f)) is not None:
        send(g, [job(a) for a in c])
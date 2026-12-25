package boundary

// Applications choose an adapter. The process launcher cannot see Netty, even transitively.
import http.app.netty
import http.netty.nettyServer
import io.netty.channel.Channel

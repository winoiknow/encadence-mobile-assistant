package com.homelab.voiceassistant.tools

import com.homelab.voiceassistant.tools.DeviceChannel.State

/** The live connection to the tools server, if that's how this phone is set up. Owned by [WebhookService]. */
object ToolsLink {
    @Volatile var channel: DeviceChannel? = null; internal set
    @Volatile var state = State.STOPPED; private set
    /** The server confirmed it checked this phone's certificate (mTLS). */
    @Volatile var clientVerified = false; private set

    /** Told of changes on any thread. */
    @Volatile var onChange: (() -> Unit)? = null

    internal fun update(new: State, verified: Boolean) {
        state = new
        clientVerified = verified
        com.homelab.voiceassistant.ui.TurnUi.linkChanged()
        onChange?.invoke()
    }
}

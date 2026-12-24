package lauz.dev.ui.agents

import java.util.concurrent.TimeUnit
import lauz.dev.core.json.Json

// ---------- permission ----------

@Throws(Exception::class)
internal fun AgentsController.handlePermission(
    params: Map<String, Any?>
): Any? {
    val permission = AgentsController.Permission()
    permission.params = params
    permission.options = Json.arr(params, "options")
    synchronized(AgentsController.permissionQueue) {
        AgentsController.permissionQueue.add(permission)
        AgentsController.pendingPermission =
            AgentsController.permissionQueue.peek()
    }
    ui.post { renderChat() }
    permission.latch.await(30, TimeUnit.MINUTES)
    synchronized(AgentsController.permissionQueue) {
        AgentsController.permissionQueue.remove(permission)
        AgentsController.pendingPermission =
            AgentsController.permissionQueue.peek()
    }
    ui.post { renderChat() }
    if (permission.cancelled || permission.chosenOptionId == null) {
        return Json.map("outcome", Json.map("outcome", "cancelled"))
    }
    return Json.map(
        "outcome", Json.map(
            "outcome", "selected", "optionId", permission.chosenOptionId))
}

internal fun AgentsController.resolvePermission(
    optionId: String,
    cancelled: Boolean
) {
    val permission: AgentsController.Permission
    synchronized(AgentsController.permissionQueue) {
        val head = AgentsController.permissionQueue.peek()
        if (head == null || head.resolved) return
        head.resolved = true
        permission = head
    }
    permission.chosenOptionId = optionId
    permission.cancelled = cancelled
    permission.latch.countDown()
}

internal fun AgentsController.cancelAllPermissions() {
    val all: List<AgentsController.Permission>
    synchronized(AgentsController.permissionQueue) {
        all = ArrayList(AgentsController.permissionQueue)
        for (permission in all) {
            if (!permission.resolved) {
                permission.resolved = true
                permission.cancelled = true
            }
        }
    }
    for (permission in all) permission.latch.countDown()
}

package tbtest.reglife;

import java.util.UUID;

/** 假“皮囊”：普通对象，持有归属 UUID；静态 remove* 方法用于验证撤登记调用。 */
public class Shell {
    private UUID ownerId;
    public static int removeForOwnerCalls;
    public static int removeClientForOwnerCalls;

    public UUID ownerId() {
        return ownerId;
    }

    public void setOwnerId(UUID id) {
        this.ownerId = id;
    }

    public static void removeForOwner(UUID id) {
        removeForOwnerCalls++;
    }

    public static void removeClientForOwner(UUID id) {
        removeClientForOwnerCalls++;
    }
}

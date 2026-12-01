// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.reflect.Field;
import java.util.Map;
import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.meter.BaseMeter;
import org.apache.skywalking.apm.agent.core.meter.MeterService;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

public final class PoolConfigSmoke {
    public static void main(String[] args) throws Exception {
        boolean enabled = "filters".equals(args[0]);
        ThreadPoolTaskExecutor[] pools = new ThreadPoolTaskExecutor[4];
        String[] names = {"Other-", "Selected-Skip-", "Selected-First-", "Selected-Second-"};
        try {
            for (int i = 0; i < names.length; i++) {
                pools[i] = new ThreadPoolTaskExecutor();
                pools[i].setThreadNamePrefix(names[i]);
                pools[i].initialize();
            }
            for (int i = 0; i < names.length; i++) {
                int expected = "lightweight".equals(args[0]) ? 6 : enabled && i == 2 ? 9 : 0;
                int actual = count(names[i]);
                if (actual != expected) throw new AssertionError(names[i] + ": " + actual + " != " + expected);
            }
        } finally {
            for (ThreadPoolTaskExecutor pool : pools) if (pool != null) pool.shutdown();
        }
        System.out.println("Pool config " + args[0] + " passed");
        System.exit(0);
    }

    private static int count(String name) throws Exception {
        Field field = MeterService.class.getDeclaredField("meterMap");
        field.setAccessible(true);
        MeterService service = ServiceManager.INSTANCE.findService(MeterService.class);
        int count = 0;
        for (Object item : ((Map<?, ?>) field.get(service)).values()) {
            if (item instanceof BaseMeter && ("spring:" + name).equals(((BaseMeter) item).getTag("pool_name"))) count++;
        }
        return count;
    }
}

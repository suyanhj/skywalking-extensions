# SPDX-License-Identifier: Apache-2.0
ARG AGENT_VERSION=9.6.0
FROM apache/skywalking-java-agent:${AGENT_VERSION}-alpine
COPY plugins/*.jar /skywalking/agent/plugins/
COPY agent.config /tmp/extension-agent.config
# Fresh upstream image only: never silently override existing plugin switches.
RUN set -eu; \
    target=/skywalking/agent/config/agent.config; \
    test -f "$target"; \
    if grep -Eq '^[[:space:]]*plugin\.(springevent|springthreadpool)\.' "$target"; then exit 1; fi; \
    printf '\n# SkyWalking Extensions\n' >> "$target"; \
    cat /tmp/extension-agent.config >> "$target"; \
    rm /tmp/extension-agent.config

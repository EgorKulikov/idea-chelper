# Everything the end-to-end tests need, with a display of its own: the IDEs and Visual Studio Code that the
# tests start open their windows on a virtual screen inside the container, not on yours. See run.sh.
FROM ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
        ca-certificates curl git unzip zip xz-utils rsync procps \
        openjdk-21-jdk-headless \
        build-essential cmake ninja-build gdb pkg-config \
        python3 python3-venv python3-pip \
        xvfb xauth openbox dbus-x11 x11-utils xclip \
        libgtk-3-0 libnss3 libnspr4 libasound2t64 libgbm1 libxss1 libxkbfile1 libsecret-1-0 libxshmfence1 \
        libxtst6 libxi6 libxrender1 libxrandr2 libxcomposite1 libxdamage1 libxfixes3 libxcursor1 libxext6 \
        libx11-xcb1 libdrm2 libatk1.0-0 libatk-bridge2.0-0 libcups2 libpango-1.0-0 libcairo2 libfreetype6 \
        libfontconfig1 fonts-dejavu fonts-liberation libglib2.0-bin \
    && rm -rf /var/lib/apt/lists/*

# Node for the extension
RUN curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
    && apt-get install -y --no-install-recommends nodejs && rm -rf /var/lib/apt/lists/*

# Rust, for everybody: the toolchain is in the image, what cargo downloads goes to the cache (CARGO_HOME)
ENV RUSTUP_HOME=/opt/rustup
RUN curl -fsSL https://sh.rustup.rs | CARGO_HOME=/opt/cargo sh -s -- -y --profile minimal --default-toolchain stable \
    && chmod -R a+rX /opt/rustup /opt/cargo
ENV PATH=/opt/cargo/bin:$PATH JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64

# the one who runs the tests is you: what is written to the caches is yours
ARG UID=1000
ARG GID=1000
RUN (getent group $GID || groupadd -g $GID dev) \
    && (getent passwd $UID && usermod -l dev -d /home/dev -m $(getent passwd $UID | cut -d: -f1) || useradd -m -u $UID -g $GID dev)

COPY entry.sh /usr/local/bin/chelper-e2e
RUN chmod +x /usr/local/bin/chelper-e2e
ENTRYPOINT ["/usr/local/bin/chelper-e2e"]

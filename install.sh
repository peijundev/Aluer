#!/bin/bash

# Aluer ServerUtility 一键安装脚本

echo "========================================="
echo "  Aluer ServerUtility 一键部署"
echo "========================================="

# 检查root权限
if [ "$EUID" -ne 0 ]; then 
   echo "请使用 sudo 运行此脚本"
   exit 1
fi

# 1. 安装Java
echo "[1/5] 正在安装 Java 21..."
if command -v java &> /dev/null; then
    echo "Java已安装: $(java -version 2>&1 | head -1)"
else
    apt update && apt install openjdk-21-jdk -y
    echo "Java 安装完成"
fi

# 2. 创建工作目录
echo "[2/5] 创建工作目录..."
mkdir -p /opt/serverutility
cd /opt/serverutility
echo "工作目录: /opt/serverutility"

# 3. 提示上传jar
echo "[3/5] 上传 jar 包..."
echo "请将 aluer-serverutility.jar 上传到 /opt/serverutility/"
echo "上传命令: scp aluer-serverutility.jar user@你的服务器IP:/opt/serverutility/"
echo ""

# 等待jar文件
while [ ! -f aluer-serverutility.jar ]; do
    echo "等待上传 jar 包... (按 Ctrl+C 退出)"
    sleep 5
done
echo "jar 包已就绪"

# 4. 配置systemd服务
echo "[4/5] 配置系统服务..."
cat > /etc/systemd/system/aluer.service << 'EOF'
[Unit]
Description=Aluer ServerUtility
After=network.target

[Service]
Type=simple
User=root
WorkingDirectory=/opt/serverutility
Environment=SVC=1
ExecStart=/usr/bin/java -jar /opt/serverutility/aluer-serverutility.jar
ExecStop=/bin/kill -15 $MAINPID
Restart=always
RestartSec=10

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable aluer

# 5. 启动服务
echo "[5/5] 启动服务..."
systemctl start aluer
sleep 3

# 检查状态
if systemctl is-active --quiet aluer; then
    echo ""
    echo "========================================="
    echo "  ✓ 部署成功!"
    echo "========================================="
    echo ""
    echo "远程连接材料: journalctl -u aluer -n 80 --no-pager"
    echo "在另一台机器打开 Aluer 桌面端，选择“连接已有引擎”并填写日志中的引擎地址与访问令牌"
    echo ""
    echo "管理命令:"
    echo "  查看状态: systemctl status aluer"
    echo "  查看日志: journalctl -u aluer -f"
    echo "  重启服务: systemctl restart aluer"
    echo "  停止服务: systemctl stop aluer"
else
    echo ""
    echo "部署失败，请查看日志:"
    echo "  journalctl -u aluer"
fi

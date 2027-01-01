#!/bin/bash

# Aluer ServerUtility 启动脚本

cd /opt/serverutility

echo "正在启动服务..."
export SVC=1
nohup java -jar aluer-serverutility.jar > aluer-serverutility.log 2>&1 &

PID=$!
echo "服务已启动, PID: $PID"
echo "查看远程连接地址与访问令牌: tail -f aluer-serverutility.log"

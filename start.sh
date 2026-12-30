#!/bin/bash

# Aluer ServerUtility 启动脚本

cd /opt/serverutility

echo "正在启动服务..."
nohup java -jar aluer-serverutility.jar --spring.profiles.active=server > aluer-serverutility.log 2>&1 &

PID=$!
echo "服务已启动, PID: $PID"
echo "查看日志: tail -f aluer-serverutility.log"

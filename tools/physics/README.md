# 载具物理开发工具

从仓库根目录执行以下命令。Gradle 使用 JDK 17，默认从 `libs/maven` 解析随仓库提供的 SparkCore。

## 检查几何与结构

用项目的模型读取器检查候选模型中的负重轮参考方块。将 `MODEL_JSON` 换成候选模型路径。检查会编译项目，无需启动客户端或创建世界。

```bash
./gradlew -I tools/physics/wheel-cube-reference.init.gradle auditWheelCubeReferences -PwheelReferenceModel=MODEL_JSON
./gradlew -I tools/physics/envelope-dimensions.init.gradle auditEnvelopeDimensions
```

`bash tools/physics/verify-basic-structure.sh` 会离线运行选定的单元测试，再启动 Forge GameTest 服务端检查基本结构。请先准备好依赖缓存。驾驶、换向和高速通过性需要另行实测。

## 准备独立的测试目录

```bash
python3 tools/physics/prepare_seed_replay.py --seed 3837692264114305011
```

默认从 `run/` 复制运行配置和模组，在 `run/physics-replays/` 下生成独立目录。可用 `--source-run` 和 `--output-root` 指定其他路径。脚本不会复制存档或启动 Gradle，运行结束后会打印使用新目录的命令。相同的种子只固定世界生成输入，线程调度和实体随机过程仍可能不同。

## 汇总物理日志

```bash
python3 tools/physics/summarize_track_trace.py run/logs/latest.log
python3 -m unittest discover -s tools/physics -p 'test_*.py'
```

采集日志时可给 Gradle 的 `runGameTestServer` 任务传入 `-PphysicsTraceSteps=1200`。汇总后核对实际样本数、完成的测试数和服务端最终结果。采样会影响耗时，做性能对比时应保持相同的采样设置。

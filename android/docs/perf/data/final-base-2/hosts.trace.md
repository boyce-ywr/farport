trace window: 5373 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     104.5     1.29     2.23
AndroidOwner:measureAndLayout                           164      60.7     0.37     0.89
animation                                                73      47.9     0.66     1.14
compose:lazy:prefetch:compose                            45      40.6     0.90     1.36
traversal                                                81      31.6     0.39     0.95
draw-VRI[MainActivity]                                   81      31.0     0.38     0.95
Compose:recompose                                        45      30.4     0.68     1.06
compose:lazy:prefetch:execute:urgent                     16      27.1     1.70     2.49
Record View#draw()                                       81      26.4     0.33     0.89
input                                                    81      24.5     0.30     0.52
VRI[MainActivity]                                        81      24.3     0.30     0.51
compose:lazy:prefetch:measure                            45      20.7     0.46     0.75
AndroidOwner:onTouch                                     96      18.9     0.20     0.67
AndroidOwner:draw                                        80      18.2     0.23     0.74
TextStringSimpleNode::measure                           107      15.9     0.15     0.42
compose:lazy:prefetch:apply                              45      13.8     0.31     0.56
PausedComposition:applyChanges                           45      13.3     0.30     0.55
AndroidOwner:outOfFrameExecutor                          44       6.9     0.16     0.37
Compose:deactivate                                       45       6.4     0.14     0.36
Compose:recordChanges                                    45       5.2     0.11     0.21
TextLayout:initLayout                                   104       4.5     0.04     0.12
postAndWait                                              81       4.0     0.05     0.08
Compose:onForgotten                                      64       3.3     0.05     0.23
Constructing StaticLayout                               104       3.1     0.03     0.08
Compose:onPositionedCallbacks                           119       1.6     0.01     0.05
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.02
Compose:onRemembered                                     45       0.9     0.02     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xc5e4b      1       0.8     0.84     0.84
ViewPostImeInputStage id=0xc5e4b#                         1       0.8     0.79     0.79
deliverInputEvent src=0x# eventTimeNano=# id=0xc5d2b      1       0.5     0.52     0.52
ViewPostImeInputStage id=0xc5d2b#                         1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xd23b6      1       0.5     0.48     0.48
deliverInputEvent src=0x# eventTimeNano=# id=0xe#c#       1       0.5     0.48     0.48
deliverInputEvent src=0x# eventTimeNano=# id=0xe68be      1       0.5     0.47     0.47
ViewPostImeInputStage id=0xd23b6f93                       1       0.5     0.46     0.46
ViewPostImeInputStage id=0xe#c#                           1       0.5     0.45     0.45
ViewPostImeInputStage id=0xe68be72d                       1       0.4     0.44     0.44
deliverInputEvent src=0x# eventTimeNano=# id=0xe5cdf      1       0.4     0.43     0.43
compose:lazy:prefetch:resolve-nested                     45       0.4     0.01     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xe#e#       1       0.4     0.43     0.43

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     479.1     5.92     6.93
Drawing  0.00  0.00 #.00 #.00                            81     472.1     5.83     6.72
eglSwapBuffersWithDamageKHR                              81     437.4     5.40     6.11
egl::Surface::swapWithDamage                             81     436.9     5.39     6.10
WindowSurfaceVk::swapImpl                                81     436.6     5.39     6.10
WindowSurfaceVk::present                                 81     436.5     5.39     6.09
QueuePresentKHR                                          81     431.9     5.33     6.03
flush commands                                           81      21.5     0.27     0.36
~GraphicBuffer                                           81      15.8     0.20     0.28
freeBuffer                                               81      15.7     0.19     0.28
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.9     0.07     0.15
queueBuffer                                             162       9.3     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       4.8     0.03     0.08
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.1     0.03     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.5     0.04     0.09
FillRectOp                                              792       3.5     0.00     0.04
Renderer::flushRenderPassCommands                       162       3.4     0.02     0.06
RenderPassCommandBufferHelper::flushToPrimary           162       3.2     0.02     0.06
AtlasTextOp                                             482       3.0     0.01     0.05
CircularRRectOp                                        1056       2.9     0.00     0.05
PathStencilCoverOp                                      162       2.8     0.02     0.06
SecondaryCommandBuffer::executeCommands                 246       2.7     0.01     0.06
syncFrameState                                           81       2.4     0.03     0.05
prepareTree                                              81       2.2     0.03     0.05
Renderer::flushOutsideRPCommands                         84       1.5     0.02     0.03
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.3     0.02     0.03
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
query                                                  1863       1.0     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.00     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
DrawAtlasPathOp                                         162       0.7     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CircleOp                                                118       0.5     0.00     0.02
CommandQueue::queueSubmit                               162       0.5     0.00     0.01
dumpingMemoryStatistics                                  81       0.5     0.01     0.02
unlock                                                   81       0.5     0.01     0.02

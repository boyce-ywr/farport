trace window: 5383 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     112.1     1.38    10.48
AndroidOwner:measureAndLayout                           169      67.9     0.40     8.22
animation                                                76      56.1     0.74     8.81
compose:lazy:prefetch:compose                            46      43.3     0.94     1.26
compose:lazy:prefetch:execute:urgent                     19      33.3     1.75     2.37
Compose:recompose                                        46      32.5     0.71     0.95
traversal                                                81      29.8     0.37     0.99
draw-VRI[MainActivity]                                   81      29.1     0.36     0.98
input                                                    81      25.7     0.32     1.33
VRI[MainActivity]                                        81      25.5     0.31     1.32
Record View#draw()                                       81      24.7     0.31     0.92
AndroidOwner:onTouch                                     96      20.3     0.21     1.11
compose:lazy:prefetch:measure                            46      20.1     0.44     0.66
AndroidOwner:draw                                        80      16.8     0.21     0.76
TextStringSimpleNode::measure                           107      15.4     0.14     0.33
compose:lazy:prefetch:apply                              46      13.3     0.29     0.43
PausedComposition:applyChanges                           46      12.8     0.28     0.42
AndroidOwner:outOfFrameExecutor                          45       8.1     0.18     0.38
Compose:deactivate                                       46       7.4     0.16     0.36
Compose:recordChanges                                    46       5.1     0.11     0.17
TextLayout:initLayout                                   104       4.5     0.04     0.09
Compose:onForgotten                                      65       4.0     0.06     0.24
postAndWait                                              81       3.8     0.05     0.07
Constructing StaticLayout                               104       3.1     0.03     0.06
Compose:onPositionedCallbacks                           123       1.6     0.01     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xc#cd2      1       1.3     1.27     1.27
ViewPostImeInputStage id=0xc#cd2                          1       1.2     1.25     1.25
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
Compose:onRemembered                                     46       0.9     0.02     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xd#         1       0.7     0.74     0.74
ViewPostImeInputStage id=0xd#                             1       0.7     0.69     0.69
deliverInputEvent src=0x# eventTimeNano=# id=0xcbeed      1       0.6     0.57     0.57
ViewPostImeInputStage id=0xcbeede06                       1       0.5     0.54     0.54
deliverInputEvent src=0x# eventTimeNano=# id=0xc#fdd      1       0.5     0.50     0.50
deliverInputEvent src=0x# eventTimeNano=# id=0xf8c#c      1       0.5     0.49     0.49
deliverInputEvent src=0x# eventTimeNano=# id=0xe1f6c      1       0.5     0.47     0.47
ViewPostImeInputStage id=0xc#fdd0                         1       0.5     0.47     0.47
deliverInputEvent src=0x# eventTimeNano=# id=0xda#ac      1       0.5     0.47     0.47
ViewPostImeInputStage id=0xf8c#c                          1       0.5     0.46     0.46
ViewPostImeInputStage id=0xe1f6cb0f                       1       0.4     0.45     0.45

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     492.9     6.09     6.96
Drawing  0.00  0.00 #.00 #.00                            81     485.5     5.99     6.85
eglSwapBuffersWithDamageKHR                              81     448.1     5.53     6.19
egl::Surface::swapWithDamage                             81     447.6     5.53     6.18
WindowSurfaceVk::swapImpl                                81     447.2     5.52     6.18
WindowSurfaceVk::present                                 81     447.1     5.52     6.18
QueuePresentKHR                                          81     442.3     5.46     6.11
flush commands                                           81      23.1     0.29     0.42
~GraphicBuffer                                           81      17.9     0.22     0.35
freeBuffer                                               81      17.9     0.22     0.35
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.5     0.08     0.18
queueBuffer                                             162       9.4     0.06     0.15
ContextVk::flushAndSubmitCommands                       162       5.1     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.5     0.03     0.09
FillRectOp                                              792       4.0     0.01     0.05
Renderer::flushRenderPassCommands                       162       3.6     0.02     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.5     0.04     0.07
RenderPassCommandBufferHelper::flushToPrimary           162       3.4     0.02     0.06
AtlasTextOp                                             494       3.2     0.01     0.05
CircularRRectOp                                        1054       3.1     0.00     0.05
PathStencilCoverOp                                      162       2.9     0.02     0.05
SecondaryCommandBuffer::executeCommands                 245       2.9     0.01     0.06
syncFrameState                                           81       2.2     0.03     0.05
prepareTree                                              81       1.9     0.02     0.04
Renderer::flushOutsideRPCommands                         83       1.7     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.6     0.01     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.4     0.01     0.02
Acquire Swap Image Before Swap                           81       1.2     0.02     0.10
importBuffer                                             81       1.2     0.01     0.02
AcquireNextImageKHR                                      81       1.1     0.01     0.10
query                                                  1863       1.1     0.00     0.00
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.9     0.01     0.09
CommandQueue::submitCommands                            162       0.9     0.01     0.01
DrawAtlasPathOp                                         162       0.8     0.00     0.03
egl::Surface::prepareSwap                               162       0.8     0.00     0.02
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
CommandQueue::queueSubmit                               162       0.6     0.00     0.01
dumpingMemoryStatistics                                  81       0.5     0.01     0.02
dequeueBuffer                                            81       0.5     0.01     0.02
unlock                                                   81       0.5     0.01     0.02

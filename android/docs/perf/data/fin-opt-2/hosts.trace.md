trace window: 5381 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     100.7     1.24     2.31
AndroidOwner:measureAndLayout                           126      56.1     0.45     0.82
animation                                                74      49.8     0.67     1.05
compose:lazy:prefetch:compose                            45      34.6     0.77     1.07
compose:lazy:prefetch:execute:urgent                     20      30.3     1.51     2.15
traversal                                                81      26.5     0.33     0.93
draw-VRI[MainActivity]                                   81      25.9     0.32     0.92
Compose:recompose                                        45      25.3     0.56     0.80
input                                                    81      23.9     0.30     0.48
VRI[MainActivity]                                        81      23.7     0.29     0.48
Record View#draw()                                       81      21.3     0.26     0.86
AndroidOwner:onTouch                                     96      18.8     0.20     0.58
AndroidOwner:draw                                        79      18.8     0.24     0.84
compose:lazy:prefetch:measure                            45      18.4     0.41     0.61
TextStringSimpleNode::measure                           102      14.1     0.14     0.35
compose:lazy:prefetch:apply                              45      12.6     0.28     0.46
PausedComposition:applyChanges                           45      12.1     0.27     0.44
AndroidOwner:outOfFrameExecutor                          45       5.7     0.13     0.27
Compose:deactivate                                       45       5.1     0.11     0.26
Compose:recordChanges                                    45       4.5     0.10     0.18
TextLayout:initLayout                                    99       4.1     0.04     0.09
postAndWait                                              81       4.0     0.05     0.07
Constructing StaticLayout                                99       2.8     0.03     0.06
Compose:onForgotten                                      63       2.7     0.04     0.19
Compose:onPositionedCallbacks                            81       1.4     0.02     0.03
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xd77d9      1       0.7     0.73     0.73
ViewPostImeInputStage id=0xd77d9e05                       1       0.7     0.68     0.68
deliverInputEvent src=0x# eventTimeNano=# id=0xf#e#       2       0.6     0.30     0.34
ViewPostImeInputStage id=0xf#e#                           2       0.6     0.28     0.32
deliverInputEvent src=0x# eventTimeNano=# id=0xea#ff      1       0.5     0.53     0.53
deliverInputEvent src=0x# eventTimeNano=# id=0xf1ce#      1       0.5     0.50     0.50
Compose:onRemembered                                     45       0.5     0.01     0.01
ViewPostImeInputStage id=0xea#ff                          1       0.5     0.50     0.50
deliverInputEvent src=0x# eventTimeNano=# id=0xea#d7      1       0.5     0.49     0.49
ViewPostImeInputStage id=0xf1ce#c                         1       0.5     0.48     0.48
ViewPostImeInputStage id=0xea#d7d                         1       0.5     0.46     0.46
deliverInputEvent src=0x# eventTimeNano=# id=0xeef2a      1       0.5     0.45     0.45
deliverInputEvent src=0x# eventTimeNano=# id=0xed6a#      1       0.5     0.45     0.45
deliverInputEvent src=0x# eventTimeNano=# id=0xf2fb7      1       0.4     0.43     0.43

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     472.9     5.84     6.83
Drawing  0.00  0.00 #.00 #.00                            81     466.1     5.75     6.74
eglSwapBuffersWithDamageKHR                              81     432.8     5.34     6.24
egl::Surface::swapWithDamage                             81     432.4     5.34     6.23
WindowSurfaceVk::swapImpl                                81     432.1     5.33     6.23
WindowSurfaceVk::present                                 81     431.9     5.33     6.23
QueuePresentKHR                                          81     427.6     5.28     6.18
flush commands                                           81      20.4     0.25     0.36
~GraphicBuffer                                           81      14.8     0.18     0.28
freeBuffer                                               81      14.8     0.18     0.28
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.1     0.07     0.12
queueBuffer                                             162       9.3     0.06     0.17
ContextVk::flushAndSubmitCommands                       162       4.6     0.03     0.08
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.0     0.02     0.08
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.5     0.04     0.07
Renderer::flushRenderPassCommands                       162       3.3     0.02     0.06
FillRectOp                                              790       3.2     0.00     0.04
RenderPassCommandBufferHelper::flushToPrimary           162       3.1     0.02     0.06
AtlasTextOp                                             520       2.8     0.01     0.05
CircularRRectOp                                        1066       2.7     0.00     0.04
SecondaryCommandBuffer::executeCommands                 247       2.7     0.01     0.05
PathStencilCoverOp                                      162       2.6     0.02     0.05
syncFrameState                                           81       2.4     0.03     0.05
prepareTree                                              81       2.1     0.03     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
Renderer::flushOutsideRPCommands                         85       1.4     0.02     0.03
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
importBuffer                                             81       1.2     0.01     0.02
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
query                                                  1863       1.0     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.00     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.8     0.01     0.06
DrawAtlasPathOp                                         162       0.7     0.00     0.02
CircleOp                                                166       0.7     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.5     0.00     0.01
CALLBACK_ANIMATION                                       67       0.5     0.01     0.01
unlock                                                   81       0.5     0.01     0.01

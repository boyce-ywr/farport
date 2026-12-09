trace window: 5383 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     112.7     1.39    11.36
animation                                                74      52.3     0.71     9.63
AndroidOwner:measureAndLayout                           168      51.2     0.30     1.59
compose:lazy:prefetch:execute:urgent                     39      41.0     1.05     1.38
traversal                                                81      34.3     0.42     8.36
draw-VRI[MainActivity]                                   81      33.7     0.42     8.35
compose:lazy:prefetch:compose                            55      26.9     0.49     0.66
input                                                    81      25.6     0.32     0.81
VRI[MainActivity]                                        81      25.4     0.31     0.79
Record View#draw()                                       81      21.0     0.26     0.79
Compose:recompose                                        96      19.9     0.21     0.48
AndroidOwner:onTouch                                     96      19.8     0.21     0.62
compose:lazy:prefetch:measure                            55      18.7     0.34     0.51
AndroidOwner:draw                                        80      17.9     0.22     0.73
TextStringSimpleNode::measure                           108      16.5     0.15     0.33
compose:lazy:prefetch:apply                              55      10.1     0.18     0.26
PausedComposition:applyChanges                           55       9.6     0.17     0.24
Recomposer:recompose                                      3       9.3     3.10     8.44
AndroidOwner:outOfFrameExecutor                          54       6.0     0.11     0.24
Compose:deactivate                                       56       5.4     0.10     0.23
TextLayout:initLayout                                   108       4.8     0.04     0.10
postAndWait                                              81       4.4     0.05     0.09
Constructing StaticLayout                               108       3.5     0.03     0.07
Compose:recordChanges                                    55       3.0     0.05     0.07
Compose:onForgotten                                      56       2.9     0.05     0.17
Compose:onPositionedCallbacks                            83       1.1     0.01     0.04
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xf1b0b      1       0.8     0.76     0.76
ViewPostImeInputStage id=0xf1b0bbca                       1       0.7     0.71     0.71
deliverInputEvent src=0x# eventTimeNano=# id=0xe97f8      1       0.7     0.71     0.71
ViewPostImeInputStage id=0xe97f8f65                       1       0.7     0.67     0.67
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         3       0.7     0.22     0.26
ViewPostImeInputStage id=0xf#                             3       0.6     0.20     0.25
deliverInputEvent src=0x# eventTimeNano=# id=0xc#         2       0.6     0.28     0.35
deliverInputEvent src=0x# eventTimeNano=# id=0xf83ba      1       0.5     0.54     0.54
ViewPostImeInputStage id=0xc#                             2       0.5     0.26     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xe1e6b      1       0.5     0.52     0.52
ViewPostImeInputStage id=0xf83baf85                       1       0.5     0.51     0.51
deliverInputEvent src=0x# eventTimeNano=# id=0xfc9c3      1       0.5     0.51     0.51
Compose:onRemembered                                     55       0.5     0.01     0.03

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     599.5     7.40     8.42
Drawing  0.00  0.00 #.00 #.00                            81     592.2     7.31     8.34
eglSwapBuffersWithDamageKHR                              81     552.6     6.82     7.85
egl::Surface::swapWithDamage                             81     552.1     6.82     7.84
WindowSurfaceVk::swapImpl                                81     551.8     6.81     7.84
WindowSurfaceVk::present                                 81     551.6     6.81     7.83
QueuePresentKHR                                          81     546.4     6.75     7.76
flush commands                                           81      22.4     0.28     0.36
~GraphicBuffer                                           81      17.4     0.22     0.46
freeBuffer                                               81      17.3     0.21     0.46
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.4     0.08     0.14
queueBuffer                                             162       9.2     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.5     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.6     0.03     0.08
FillRectOp                                              702       4.0     0.01     0.06
Renderer::flushRenderPassCommands                       162       3.8     0.02     0.08
RenderPassCommandBufferHelper::flushToPrimary           162       3.6     0.02     0.08
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.4     0.04     0.06
AtlasTextOp                                             544       3.3     0.01     0.05
SecondaryCommandBuffer::executeCommands                 244       3.1     0.01     0.07
PathStencilCoverOp                                      162       2.8     0.02     0.05
syncFrameState                                           81       2.8     0.03     0.06
prepareTree                                              81       2.5     0.03     0.06
Renderer::flushOutsideRPCommands                         82       1.7     0.02     0.03
CircularRRectOp                                         626       1.7     0.00     0.02
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     45       1.6     0.04     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.3     0.02     0.03
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.01     0.01
DrawAtlasPathOp                                         534       1.1     0.00     0.02
query                                                  1863       1.0     0.00     0.01
Acquire Swap Image Before Swap                           81       1.0     0.01     0.10
AcquireNextImageKHR                                      81       0.9     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.01     0.02
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.7     0.01     0.09
egl::Surface::prepareSwap                               162       0.6     0.00     0.02
FillRRectOp                                             162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.6     0.00     0.01
CircleOp                                                144       0.6     0.00     0.02

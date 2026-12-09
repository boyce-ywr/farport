trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      46.7     0.58     1.82
AndroidOwner:measureAndLayout                           167      22.2     0.13     0.42
traversal                                                81      17.4     0.21     0.74
draw-VRI[MainActivity]                                   81      16.7     0.21     0.73
animation                                                74      16.6     0.22     0.62
compose:lazy:prefetch:compose                            46      14.5     0.32     0.46
input                                                    81      12.3     0.15     0.94
Record View#draw()                                       81      12.3     0.15     0.66
VRI[MainActivity]                                        81      12.2     0.15     0.93
Compose:recompose                                        46      12.1     0.26     0.39
compose:lazy:prefetch:execute:urgent                     17      11.1     0.65     0.88
AndroidOwner:draw                                        81      10.0     0.12     0.64
compose:lazy:prefetch:measure                            46       9.9     0.21     0.33
TextStringSimpleNode::measure                           107       8.7     0.08     0.22
AndroidOwner:onTouch                                     96       6.9     0.07     0.82
postAndWait                                              81       3.9     0.05     0.10
compose:lazy:prefetch:apply                              46       3.7     0.08     0.13
PausedComposition:applyChanges                           46       3.5     0.08     0.12
TextLayout:initLayout                                   104       3.5     0.03     0.07
AndroidOwner:outOfFrameExecutor                          44       3.2     0.07     0.17
Constructing StaticLayout                               104       3.0     0.03     0.06
Compose:deactivate                                       46       3.0     0.06     0.17
Compose:onForgotten                                      65       1.4     0.02     0.13
Compose:recordChanges                                    46       1.0     0.02     0.05
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xedf3a      1       0.9     0.89     0.89
ViewPostImeInputStage id=0xedf3a#                         1       0.9     0.88     0.88
Compose:onPositionedCallbacks                           121       0.5     0.00     0.01
Choreographer#onVsync                                    81       0.4     0.00     0.07
Compose:onRemembered                                     46       0.4     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xfbfb6      1       0.3     0.31     0.31
ViewPostImeInputStage id=0xfbfb69e7                       1       0.3     0.27     0.27
deliverInputEvent src=0x# eventTimeNano=# id=0xe#         2       0.2     0.11     0.12
deliverInputEvent src=0x# eventTimeNano=# id=0xfb#b6      1       0.2     0.21     0.21
deliverInputEvent src=0x# eventTimeNano=# id=0xddeca      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xedc#f      1       0.2     0.18     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xc#         2       0.2     0.09     0.10
ViewPostImeInputStage id=0xfb#b6b                         1       0.2     0.18     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xebf2f      1       0.2     0.18     0.18
ViewPostImeInputStage id=0xe#                             2       0.2     0.09     0.11

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     482.4     5.96     8.52
Drawing  0.00  0.00 #.00 #.00                            81     475.5     5.87     8.39
eglSwapBuffersWithDamageKHR                              81     439.6     5.43     7.10
egl::Surface::swapWithDamage                             81     439.1     5.42     7.10
WindowSurfaceVk::swapImpl                                81     438.8     5.42     7.09
WindowSurfaceVk::present                                 81     438.7     5.42     7.09
QueuePresentKHR                                          81     434.3     5.36     7.00
flush commands                                           81      21.0     0.26     0.37
~GraphicBuffer                                           81      15.8     0.19     0.47
freeBuffer                                               81      15.7     0.19     0.47
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.6     0.07     0.14
queueBuffer                                             162       9.2     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       4.7     0.03     0.08
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.0     0.02     0.08
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.4     0.04     0.07
FillRectOp                                              796       3.4     0.00     0.05
Renderer::flushRenderPassCommands                       162       3.1     0.02     0.05
RenderPassCommandBufferHelper::flushToPrimary           162       2.9     0.02     0.05
AtlasTextOp                                             486       2.8     0.01     0.03
CircularRRectOp                                        1052       2.8     0.00     0.04
PathStencilCoverOp                                      162       2.6     0.02     0.05
SecondaryCommandBuffer::executeCommands                 245       2.5     0.01     0.05
reportMetricsWithPresentTime                             81       2.4     0.03     1.65
syncFrameState                                           81       2.4     0.03     0.06
prepareTree                                              81       2.1     0.03     0.06
Renderer::flushOutsideRPCommands                         83       1.5     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.01     0.01
importBuffer                                             81       1.2     0.01     0.02
Acquire Swap Image Before Swap                           81       1.1     0.01     0.12
query                                                  1863       1.0     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.12
CommandQueue::submitCommands                            162       0.8     0.01     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.11
CircleOp                                                174       0.7     0.00     0.01
DrawAtlasPathOp                                         162       0.7     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.6     0.00     0.02
CALLBACK_ANIMATION                                       71       0.5     0.01     0.01
dumpingMemoryStatistics                                  81       0.5     0.01     0.02
